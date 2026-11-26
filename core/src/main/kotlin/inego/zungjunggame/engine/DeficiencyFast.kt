package inego.zungjunggame.engine

import kotlin.math.max
import kotlin.math.min

/**
 * Zero-boxing open-addressed `Long -> Int` cache for per-decision hand deficiency
 * lookups (replaces `HashMap<Long, Int>` in hot engine ranking loops).
 *
 * Uses a generation stamp so [clear] is O(1) with zero allocations.
 * Not thread-safe: owned by a single engine instance / thread.
 */
class DeficiencyCache(initialCapacity: Int = 1024) {
    private var mask: Int
    private var keys: LongArray
    private var values: IntArray
    private var stamps: IntArray
    private var generation: Int = 1
    private var count: Int = 0
    private var maxCount: Int

    init {
        var cap = 16
        while (cap < initialCapacity) cap = cap shl 1
        mask = cap - 1
        keys = LongArray(cap)
        values = IntArray(cap)
        stamps = IntArray(cap)
        maxCount = (cap * 2) / 3
    }

    fun clear() {
        generation++
        count = 0
        if (generation == 0) {
            stamps.fill(0)
            generation = 1
        }
    }

    fun getOrMissing(key: Long): Int {
        var slot = mix64(key) and mask
        val gen = generation
        while (true) {
            if (stamps[slot] != gen) return MISSING
            if (keys[slot] == key) return values[slot]
            slot = (slot + 1) and mask
        }
    }

    fun put(key: Long, value: Int) {
        if (count >= maxCount) grow()
        var slot = mix64(key) and mask
        val gen = generation
        while (stamps[slot] == gen) {
            if (keys[slot] == key) {
                values[slot] = value
                return
            }
            slot = (slot + 1) and mask
        }
        stamps[slot] = gen
        keys[slot] = key
        values[slot] = value
        count++
    }

    private fun grow() {
        val oldCap = keys.size
        val newCap = oldCap shl 1
        val newMask = newCap - 1
        val newKeys = LongArray(newCap)
        val newValues = IntArray(newCap)
        val newStamps = IntArray(newCap)
        val gen = generation
        for (i in 0 until oldCap) {
            if (stamps[i] != gen) continue
            val k = keys[i]
            var slot = mix64(k) and newMask
            while (newStamps[slot] == 1) {
                slot = (slot + 1) and newMask
            }
            newStamps[slot] = 1
            newKeys[slot] = k
            newValues[slot] = values[i]
        }
        keys = newKeys
        values = newValues
        stamps = newStamps
        mask = newMask
        generation = 1
        maxCount = (newCap * 2) / 3
    }

    companion object {
        const val MISSING: Int = Int.MIN_VALUE

        private fun mix64(k: Long): Int {
            val x = k xor (k ushr 33)
            return (x xor (x ushr 17)).toInt()
        }
    }
}

/**
 * Faster regular-hand deficiency (suit-wise enumeration) and cached acceptance.
 *
 * Ported from zj-self-play `engine/deficiency_fast.*`.
 *
 * Hot path for MC / Omniscient playouts: every engine [rank] decision.
 * Suit/honor Pareto frontiers are cached as packed primitive [IntArray]s in
 * lock-free-on-hit [IntPartCache] tables so cache hits perform zero heap
 * allocations, zero boxing, and zero [ThreadLocal] lookups.
 */
object DeficiencyFast {
    /**
     * Lock-free-on-hit primitive `Int -> IntArray` cache.
     *
     * Entries are immutable ([val] fields guarantee JMM safe publication of
     * [packed] contents on ARM64/x86 without locking on reads); table resizes
     * publish a fresh [Table] snapshot via [@Volatile].
     */
    private class IntPartCache(initialCapacity: Int) {
        class Entry(val key: Int, val packed: IntArray)
        class Table(val entries: Array<Entry?>, val mask: Int)

        @Volatile
        private var table: Table = Table(arrayOfNulls(initialCapacity), initialCapacity - 1)
        private var size: Int = 0

        fun get(key: Int): IntArray? {
            val t = table
            var slot = mix32(key) and t.mask
            while (true) {
                val e = t.entries[slot] ?: return null
                if (e.key == key) return e.packed
                slot = (slot + 1) and t.mask
            }
        }

        fun getOrPut(key: Int, compute: () -> IntArray): IntArray {
            get(key)?.let { return it }
            synchronized(this) {
                get(key)?.let { return it }
                val packed = compute()
                val entry = Entry(key, packed)
                var t = table
                if ((size + 1) * 3 >= t.entries.size * 2) {
                    val newCap = t.entries.size shl 1
                    val newMask = newCap - 1
                    val newEntries = arrayOfNulls<Entry>(newCap)
                    for (old in t.entries) {
                        if (old == null) continue
                        var s = mix32(old.key) and newMask
                        while (newEntries[s] != null) s = (s + 1) and newMask
                        newEntries[s] = old
                    }
                    var s = mix32(key) and newMask
                    while (newEntries[s] != null) s = (s + 1) and newMask
                    newEntries[s] = entry
                    size++
                    table = Table(newEntries, newMask)
                } else {
                    var s = mix32(key) and t.mask
                    while (t.entries[s] != null) s = (s + 1) and t.mask
                    t.entries[s] = entry
                    size++
                }
                return packed
            }
        }

        private fun mix32(k: Int): Int {
            var h = k
            h = h xor (h ushr 16)
            h *= -0x7a143595
            h = h xor (h ushr 13)
            return h
        }
    }

    private class IntBuf(initialCap: Int) {
        var arr: IntArray = IntArray(initialCap)
        var size: Int = 0

        fun add(v: Int) {
            if (size == arr.size) {
                arr = arr.copyOf(arr.size shl 1)
            }
            arr[size++] = v
        }

        fun toIntArray(): IntArray = arr.copyOf(size)
    }

    private val suitPartCache = IntPartCache(4096)
    private val honorPartCache = IntPartCache(1024)

    /** Base-5 positional weights `5^(8 - r)` for suits and `5^(6 - r)` for honors. */
    private val POW5_SUIT = intArrayOf(390625, 78125, 15625, 3125, 625, 125, 25, 5, 1)
    private val POW5_HONOR = intArrayOf(15625, 3125, 625, 125, 25, 5, 1)
    private val EMPTY_INT_ARRAY = IntArray(0)

    /**
     * Reusable per-decision 14-tile frontier snapshot populated by
     * [discardDeficienciesFast] and consumed by [acceptanceCountAfterDiscard]
     * so Phase 2 sweeps reuse the 3 unmodified suit/honor frontiers and the
     * unmodified half-pair combination instead of re-analyzing all 4 groups.
     */
    class DiscardContext {
        internal var openMelds: Int = 0
        internal var meldsNeeded: Int = 0
        internal var sp7Total: Int = 0
        internal var sp7Odd: Int = 0
        internal var sp13Base: Int = 99
        internal var baseKey0: Int = -1
        internal var baseKey1: Int = -1
        internal var baseKey2: Int = -1
        internal var baseKey3: Int = -1
        internal var baseG0: IntArray = EMPTY_INT_ARRAY
        internal var baseG1: IntArray = EMPTY_INT_ARRAY
        internal var baseG2: IntArray = EMPTY_INT_ARRAY
        internal var baseG3: IntArray = EMPTY_INT_ARRAY
        internal val baseG01: IntArray = IntArray(10)
        internal var baseG01Len: Int = 0
        internal val baseG23: IntArray = IntArray(10)
        internal var baseG23Len: Int = 0
        internal val concealed: IntArray = IntArray(NUM_TILE_TYPES)
    }

    /**
     * Reusable 13-tile frontier snapshot for fast 2-step 1-shanten (`def == 1`) lookahead.
     * Populated once per 13-tile hand by [prepareHand13] and reused across all accepting
     * draws `y` in [tenpaiDiscardMaskAfterAdd] so 3 of the 4 groups and the untouched
     * half-pair never recompute per draw.
     */
    class Hand13Context {
        internal var openMelds: Int = 0
        internal var meldsNeeded: Int = 0
        internal var sp7Total: Int = 0
        internal var sp7Odd: Int = 0
        internal var sp13Base: Int = 99
        internal var key0: Int = -1
        internal var key1: Int = -1
        internal var key2: Int = -1
        internal var key3: Int = -1
        internal var g0: IntArray = EMPTY_INT_ARRAY
        internal var g1: IntArray = EMPTY_INT_ARRAY
        internal var g2: IntArray = EMPTY_INT_ARRAY
        internal var g3: IntArray = EMPTY_INT_ARRAY
        internal val g01: IntArray = IntArray(10)
        internal var g01Len: Int = 0
        internal val g23: IntArray = IntArray(10)
        internal var g23Len: Int = 0
        internal val concealed: IntArray = IntArray(NUM_TILE_TYPES)
        internal val g01Work: IntArray = IntArray(10)
        internal val g23Work: IntArray = IntArray(10)
        internal val otherWork: IntArray = IntArray(10)
        internal val maxTWork: IntArray = IntArray(10)
    }

    /** Per-thread reusable buffers for acceptance sweeps. */
    private class Scratch {
        val tryTile = BooleanArray(NUM_TILE_TYPES)
        val countsWork = IntArray(NUM_TILE_TYPES)
        val trialHand = PlayerState()
        val g01 = IntArray(10)
        val g23 = IntArray(10)
        val other = IntArray(10)
        val maxT = IntArray(10)
    }

    private val scratch = ThreadLocal.withInitial { Scratch() }

    private fun packPart(melds: Int, tatsu: Int, heads: Int): Int =
        (melds shl 16) or (tatsu shl 8) or heads

    private fun partMelds(p: Int): Int = p ushr 16
    private fun partTatsu(p: Int): Int = (p ushr 8) and 0xFF
    private fun partHeads(p: Int): Int = p and 0xFF

    fun hashConcealed(concealed: IntArray): Long {
        var h = -3750763034362895579L // FNV offset basis 14695981039346656037 as signed
        for (t in 0 until NUM_TILE_TYPES) {
            h = h xor (concealed[t] + 1).toLong()
            h *= 1099511628211L
        }
        return h
    }

    fun regularDeficiencyFast(countsIn: IntArray, meldsNeededIn: Int): Int {
        val meldsNeeded = if (meldsNeededIn < 0) 0 else meldsNeededIn

        if (meldsNeeded == 0) {
            var total = 0
            var pairTypes = 0
            for (t in 0 until NUM_TILE_TYPES) {
                val c = countsIn[t]
                total += c
                if (c >= 2) ++pairTypes
            }
            if (total == 2 && pairTypes == 1) return -1
            if (total <= 1) return if (total == 1) 0 else 1
            return max(0, total - 2) + if (pairTypes > 0) 0 else 1
        }

        if (HuCheck.canDecompose(countsIn, meldsNeeded)) return -1
        return regularFromParts(countsIn, meldsNeeded)
    }

    fun handDeficiencyFast(player: PlayerState): Int =
        handDeficiencyFast(player, Deficiency.countOpenMelds(player))

    fun handDeficiencyFast(player: PlayerState, openMelds: Int): Int {
        val meldsNeeded = max(0, 4 - openMelds)
        var best = regularDeficiencyFast(player.concealed, meldsNeeded)
        if (openMelds == 0) {
            best = min(best, Deficiency.sevenPairsDeficiency(player.concealed))
            best = min(best, Deficiency.thirteenTerminalsDeficiency(player.concealed))
        }
        return best
    }

    fun handDeficiencyCached(
        player: PlayerState,
        defCache: MutableMap<Long, Int>?,
    ): Int {
        if (defCache == null) return handDeficiencyFast(player)

        val key = hashConcealed(player.concealed) xor
            (Deficiency.countOpenMelds(player).toLong() shl 56)
        defCache[key]?.let { return it }
        val value = handDeficiencyFast(player)
        defCache[key] = value
        return value
    }

    fun handDeficiencyCached(
        player: PlayerState,
        defCache: DeficiencyCache?,
    ): Int {
        if (defCache == null) return handDeficiencyFast(player)

        val key = hashConcealed(player.concealed) xor
            (Deficiency.countOpenMelds(player).toLong() shl 56)
        val cached = defCache.getOrMissing(key)
        if (cached != DeficiencyCache.MISSING) return cached
        val value = handDeficiencyFast(player)
        defCache.put(key, value)
        return value
    }

    /**
     * Fill [out] with the tile types that could reduce [player]'s deficiency given
     * [remaining] (the per-seat unseen count). The candidate walk is the same one
     * [acceptanceCountFast] uses, without adding each candidate; [out] is copied
     * out of the shared scratch so the caller may keep it across calls.
     */
    fun acceptanceTiles(
        player: PlayerState,
        remaining: IntArray,
        baseDeficiency: Int,
        out: BooleanArray,
    ) {
        if (baseDeficiency < 0) {
            out.fill(false)
            return
        }
        val s = scratch.get()
        collectAcceptanceTiles(player, remaining, baseDeficiency, s.tryTile)
        System.arraycopy(s.tryTile, 0, out, 0, NUM_TILE_TYPES)
    }

    fun acceptanceCountFast(
        player: PlayerState,
        remaining: IntArray,
        baseDeficiency: Int,
        defCache: MutableMap<Long, Int>? = null,
    ): Int = acceptanceCountIncremental(player, remaining, baseDeficiency, Deficiency.countOpenMelds(player))

    fun acceptanceCountFast(
        player: PlayerState,
        remaining: IntArray,
        baseDeficiency: Int,
        defCache: DeficiencyCache?,
    ): Int = acceptanceCountIncremental(player, remaining, baseDeficiency, Deficiency.countOpenMelds(player))

    fun acceptanceCountFast(
        player: PlayerState,
        remaining: IntArray,
        baseDeficiency: Int,
        openMelds: Int,
    ): Int = acceptanceCountIncremental(player, remaining, baseDeficiency, openMelds)

    /**
     * Exact incremental acceptance count: computes the 4 suit/honor Pareto frontiers
     * once for [player] and only re-evaluates the single modified group for each
     * candidate tile, with O(1) incremental Seven Pairs checks and early exit as
     * soon as any partition achieves `< baseDeficiency`.
     */
    private fun acceptanceCountIncremental(
        player: PlayerState,
        remaining: IntArray,
        baseDeficiency: Int,
        open: Int,
    ): Int {
        if (baseDeficiency < 0) return 0

        val meldsNeeded = max(0, 4 - open)
        val s = scratch.get()
        val tryTile = s.tryTile

        if (meldsNeeded == 0) {
            collectAcceptanceTiles(player, remaining, baseDeficiency, tryTile)
            var total = 0
            val trial = s.trialHand
            trial.copyFrom(player)
            for (tile in 0 until NUM_TILE_TYPES) {
                if (!tryTile[tile]) continue
                val avail = remaining[tile]
                if (avail <= 0) continue
                ++trial.concealed[tile]
                val next = handDeficiencyFast(trial, open)
                --trial.concealed[tile]
                if (next < baseDeficiency) total += avail
            }
            return total
        }

        val work = s.countsWork
        System.arraycopy(player.concealed, 0, work, 0, NUM_TILE_TYPES)

        // Precompute Seven Pairs / Thirteen Terminals stats once when closed.
        var sp7Total = 0
        var sp7Odd = 0
        var sp7Base = 99
        var sp13Base = 99
        if (open == 0) {
            for (t in 0 until NUM_TILE_TYPES) {
                val n = work[t]
                sp7Total += n
                if ((n and 1) == 1) ++sp7Odd
            }
            sp7Base = if (sp7Odd == 0) {
                if (sp7Total == 14) -1 else (14 - sp7Total + 1) / 2
            } else {
                (sp7Odd - 1) / 2
            }
            sp13Base = Deficiency.thirteenTerminalsDeficiency(work)
        }

        collectAcceptanceTilesWithSpecials(work, remaining, open, baseDeficiency, sp7Base, sp13Base, tryTile)

        // Check which groups actually have any candidate tile.
        var hasG0 = false
        for (t in 0 until 9) if (tryTile[t]) { hasG0 = true; break }
        var hasG1 = false
        for (t in 9 until 18) if (tryTile[t]) { hasG1 = true; break }
        var hasG2 = false
        for (t in 18 until 27) if (tryTile[t]) { hasG2 = true; break }
        var hasG3 = false
        for (t in 27 until NUM_TILE_TYPES) if (tryTile[t]) { hasG3 = true; break }
        if (!hasG0 && !hasG1 && !hasG2 && !hasG3) return 0

        val key0 = packSuit9(work, 0)
        val key1 = packSuit9(work, 9)
        val key2 = packSuit9(work, 18)
        val key3 = packHonor7(work, 27)
        val g0 = analyzeSuitKey(work, 0, key0)
        val g1 = analyzeSuitKey(work, 9, key1)
        val g2 = analyzeSuitKey(work, 18, key2)
        val g3 = analyzeHonorsKey(work, 27, key3)

        val g01 = s.g01
        val g23 = s.g23
        val other = s.other
        val maxT = s.maxT

        val g23Len = if (hasG0 || hasG1) {
            combineFrontiers(g2, g2.size, g3, g3.size, meldsNeeded, maxT, g23)
        } else {
            0
        }
        val g01Len = if (hasG2 || hasG3) {
            combineFrontiers(g0, g0.size, g1, g1.size, meldsNeeded, maxT, g01)
        } else {
            0
        }

        val checkSp7 = open == 0 && sp7Base <= baseDeficiency
        val checkSp13 = open == 0 && sp13Base <= baseDeficiency
        var total = 0

        if (hasG0) {
            val otherLen = combineFrontiers(g1, g1.size, g23, g23Len, meldsNeeded, maxT, other)
            total += sweepGroupAcceptance(
                work, remaining, tryTile, 0, 9, 0, key0, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG1) {
            val otherLen = combineFrontiers(g0, g0.size, g23, g23Len, meldsNeeded, maxT, other)
            total += sweepGroupAcceptance(
                work, remaining, tryTile, 9, 18, 9, key1, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG2) {
            val otherLen = combineFrontiers(g01, g01Len, g3, g3.size, meldsNeeded, maxT, other)
            total += sweepGroupAcceptance(
                work, remaining, tryTile, 18, 27, 18, key2, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG3) {
            val otherLen = combineFrontiers(g01, g01Len, g2, g2.size, meldsNeeded, maxT, other)
            total += sweepGroupAcceptance(
                work, remaining, tryTile, 27, NUM_TILE_TYPES, 27, key3, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }

        return total
    }

    /**
     * Exact single-tile discard deficiencies for every tile type present in
     * `player.concealed`, written into `outDefs[tile]`. Uses the same incremental
     * 1-suit Pareto frontier decomposition as [acceptanceCountIncremental] so the
     * 3 unmodified groups are never re-analyzed across the ~11 discard candidates.
     */
    fun discardDeficienciesFast(player: PlayerState, outDefs: IntArray) {
        discardDeficienciesFast(player, Deficiency.countOpenMelds(player), outDefs, null)
    }

    /**
     * Same as [discardDeficienciesFast], additionally reusing precomputed [openMelds]
     * and optionally populating [ctx] for zero-rework Phase 2 [acceptanceCountAfterDiscard]
     * queries on the same 14-tile hand.
     */
    fun discardDeficienciesFast(
        player: PlayerState,
        openMelds: Int,
        outDefs: IntArray,
        ctx: DiscardContext? = null,
    ) {
        val meldsNeeded = max(0, 4 - openMelds)
        val s = scratch.get()

        if (ctx != null) {
            ctx.openMelds = openMelds
            ctx.meldsNeeded = meldsNeeded
            System.arraycopy(player.concealed, 0, ctx.concealed, 0, NUM_TILE_TYPES)
        }

        if (meldsNeeded == 0) {
            val trial = s.trialHand
            trial.copyFrom(player)
            for (t in 0 until NUM_TILE_TYPES) {
                if (trial.concealed[t] <= 0) continue
                --trial.concealed[t]
                outDefs[t] = handDeficiencyFast(trial, openMelds)
                ++trial.concealed[t]
            }
            return
        }

        val work = s.countsWork
        System.arraycopy(player.concealed, 0, work, 0, NUM_TILE_TYPES)

        var sp7Total = 0
        var sp7Odd = 0
        var sp13Base = 99
        if (openMelds == 0) {
            for (t in 0 until NUM_TILE_TYPES) {
                val n = work[t]
                sp7Total += n
                if ((n and 1) == 1) ++sp7Odd
            }
            sp13Base = Deficiency.thirteenTerminalsDeficiency(work)
        }

        var hasG0 = false
        for (t in 0 until 9) if (work[t] > 0) { hasG0 = true; break }
        var hasG1 = false
        for (t in 9 until 18) if (work[t] > 0) { hasG1 = true; break }
        var hasG2 = false
        for (t in 18 until 27) if (work[t] > 0) { hasG2 = true; break }
        var hasG3 = false
        for (t in 27 until NUM_TILE_TYPES) if (work[t] > 0) { hasG3 = true; break }

        val key0 = packSuit9(work, 0)
        val key1 = packSuit9(work, 9)
        val key2 = packSuit9(work, 18)
        val key3 = packHonor7(work, 27)
        val g0 = analyzeSuitKey(work, 0, key0)
        val g1 = analyzeSuitKey(work, 9, key1)
        val g2 = analyzeSuitKey(work, 18, key2)
        val g3 = analyzeHonorsKey(work, 27, key3)

        val g01 = ctx?.baseG01 ?: s.g01
        val g23 = ctx?.baseG23 ?: s.g23
        val other = s.other
        val maxT = s.maxT

        val g23Len = if (ctx != null || hasG0 || hasG1) {
            combineFrontiers(g2, g2.size, g3, g3.size, meldsNeeded, maxT, g23)
        } else {
            0
        }
        val g01Len = if (ctx != null || hasG2 || hasG3) {
            combineFrontiers(g0, g0.size, g1, g1.size, meldsNeeded, maxT, g01)
        } else {
            0
        }

        if (ctx != null) {
            ctx.sp7Total = sp7Total
            ctx.sp7Odd = sp7Odd
            ctx.sp13Base = sp13Base
            ctx.baseKey0 = key0
            ctx.baseKey1 = key1
            ctx.baseKey2 = key2
            ctx.baseKey3 = key3
            ctx.baseG0 = g0
            ctx.baseG1 = g1
            ctx.baseG2 = g2
            ctx.baseG3 = g3
            ctx.baseG01Len = g01Len
            ctx.baseG23Len = g23Len
        }

        if (hasG0) {
            val otherLen = combineFrontiers(g1, g1.size, g23, g23Len, meldsNeeded, maxT, other)
            sweepGroupDiscardDef(
                work, outDefs, 0, 9, 0, key0, meldsNeeded, openMelds == 0,
                other, otherLen, sp7Total, sp7Odd, sp13Base,
            )
        }
        if (hasG1) {
            val otherLen = combineFrontiers(g0, g0.size, g23, g23Len, meldsNeeded, maxT, other)
            sweepGroupDiscardDef(
                work, outDefs, 9, 18, 9, key1, meldsNeeded, openMelds == 0,
                other, otherLen, sp7Total, sp7Odd, sp13Base,
            )
        }
        if (hasG2) {
            val otherLen = combineFrontiers(g01, g01Len, g3, g3.size, meldsNeeded, maxT, other)
            sweepGroupDiscardDef(
                work, outDefs, 18, 27, 18, key2, meldsNeeded, openMelds == 0,
                other, otherLen, sp7Total, sp7Odd, sp13Base,
            )
        }
        if (hasG3) {
            val otherLen = combineFrontiers(g01, g01Len, g2, g2.size, meldsNeeded, maxT, other)
            sweepGroupDiscardDef(
                work, outDefs, 27, NUM_TILE_TYPES, 27, key3, meldsNeeded, openMelds == 0,
                other, otherLen, sp7Total, sp7Odd, sp13Base,
            )
        }
    }

    /**
     * Exact acceptance count of `(ctx.concealed - discardTile)` reusing the 3 unmodified
     * suit/honor frontiers and the unmodified half-pair frontier saved in [ctx] by
     * [discardDeficienciesFast]. Bit-for-bit identical to [acceptanceCountFast] on the
     * post-discard hand.
     */
    fun acceptanceCountAfterDiscard(
        ctx: DiscardContext,
        discardTile: Int,
        remaining: IntArray,
        baseDeficiency: Int,
    ): Int {
        if (baseDeficiency < 0) return 0

        val open = ctx.openMelds
        val meldsNeeded = ctx.meldsNeeded
        val s = scratch.get()
        val tryTile = s.tryTile
        val work = s.countsWork
        System.arraycopy(ctx.concealed, 0, work, 0, NUM_TILE_TYPES)
        val oldDiscC = work[discardTile]
        work[discardTile] = oldDiscC - 1

        if (meldsNeeded == 0) {
            collectAcceptanceTilesWithSpecials(work, remaining, open, baseDeficiency, 99, 99, tryTile)
            var total = 0
            for (tile in 0 until NUM_TILE_TYPES) {
                if (!tryTile[tile]) continue
                val avail = remaining[tile]
                if (avail <= 0) continue
                ++work[tile]
                val next = regularDeficiencyFast(work, 0)
                --work[tile]
                if (next < baseDeficiency) total += avail
            }
            return total
        }

        // O(1) incremental Seven Pairs stats; only compute 13-Terminals when reachable
        // (removing a tile can never decrease thirteenTerminalsDeficiency).
        var sp7Total = 0
        var sp7Odd = 0
        var sp7Base = 99
        var sp13Base = 99
        if (open == 0) {
            sp7Total = ctx.sp7Total - 1
            sp7Odd = if ((oldDiscC and 1) == 1) ctx.sp7Odd - 1 else ctx.sp7Odd + 1
            sp7Base = if (sp7Odd == 0) {
                if (sp7Total == 14) -1 else (14 - sp7Total + 1) / 2
            } else {
                (sp7Odd - 1) / 2
            }
            if (ctx.sp13Base <= baseDeficiency + 2) {
                sp13Base = Deficiency.thirteenTerminalsDeficiency(work)
            }
        }

        collectAcceptanceTilesWithSpecials(work, remaining, open, baseDeficiency, sp7Base, sp13Base, tryTile)

        var hasG0 = false
        for (t in 0 until 9) if (tryTile[t]) { hasG0 = true; break }
        var hasG1 = false
        for (t in 9 until 18) if (tryTile[t]) { hasG1 = true; break }
        var hasG2 = false
        for (t in 18 until 27) if (tryTile[t]) { hasG2 = true; break }
        var hasG3 = false
        for (t in 27 until NUM_TILE_TYPES) if (tryTile[t]) { hasG3 = true; break }
        if (!hasG0 && !hasG1 && !hasG2 && !hasG3) return 0

        val modGroup = if (discardTile < 27) discardTile / 9 else 3
        var key0 = ctx.baseKey0
        var key1 = ctx.baseKey1
        var key2 = ctx.baseKey2
        var key3 = ctx.baseKey3
        var g0 = ctx.baseG0
        var g1 = ctx.baseG1
        var g2 = ctx.baseG2
        var g3 = ctx.baseG3

        when (modGroup) {
            0 -> {
                key0 = if (key0 >= 0 && oldDiscC <= 4) key0 - POW5_SUIT[discardTile] else packSuit9(work, 0)
                g0 = analyzeSuitKey(work, 0, key0)
            }
            1 -> {
                key1 = if (key1 >= 0 && oldDiscC <= 4) key1 - POW5_SUIT[discardTile - 9] else packSuit9(work, 9)
                g1 = analyzeSuitKey(work, 9, key1)
            }
            2 -> {
                key2 = if (key2 >= 0 && oldDiscC <= 4) key2 - POW5_SUIT[discardTile - 18] else packSuit9(work, 18)
                g2 = analyzeSuitKey(work, 18, key2)
            }
            else -> {
                key3 = if (key3 >= 0 && oldDiscC <= 4) key3 - POW5_HONOR[discardTile - 27] else packHonor7(work, 27)
                g3 = analyzeHonorsKey(work, 27, key3)
            }
        }

        val other = s.other
        val maxT = s.maxT

        val g23: IntArray
        val g23Len: Int
        val g01: IntArray
        val g01Len: Int
        if (modGroup <= 1) {
            // Groups 2 and 3 are untouched: reuse precomputed baseG23 directly.
            g23 = ctx.baseG23
            g23Len = ctx.baseG23Len
            g01 = s.g01
            g01Len = if (hasG2 || hasG3) {
                combineFrontiers(g0, g0.size, g1, g1.size, meldsNeeded, maxT, g01)
            } else {
                0
            }
        } else {
            // Groups 0 and 1 are untouched: reuse precomputed baseG01 directly.
            g01 = ctx.baseG01
            g01Len = ctx.baseG01Len
            g23 = s.g23
            g23Len = if (hasG0 || hasG1) {
                combineFrontiers(g2, g2.size, g3, g3.size, meldsNeeded, maxT, g23)
            } else {
                0
            }
        }

        val checkSp7 = open == 0 && sp7Base <= baseDeficiency
        val checkSp13 = open == 0 && sp13Base <= baseDeficiency
        var total = 0

        if (hasG0) {
            val otherLen = combineFrontiers(g1, g1.size, g23, g23Len, meldsNeeded, maxT, other)
            total += sweepGroupAcceptance(
                work, remaining, tryTile, 0, 9, 0, key0, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG1) {
            val otherLen = combineFrontiers(g0, g0.size, g23, g23Len, meldsNeeded, maxT, other)
            total += sweepGroupAcceptance(
                work, remaining, tryTile, 9, 18, 9, key1, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG2) {
            val otherLen = combineFrontiers(g01, g01Len, g3, g3.size, meldsNeeded, maxT, other)
            total += sweepGroupAcceptance(
                work, remaining, tryTile, 18, 27, 18, key2, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG3) {
            val otherLen = combineFrontiers(g01, g01Len, g2, g2.size, meldsNeeded, maxT, other)
            total += sweepGroupAcceptance(
                work, remaining, tryTile, 27, NUM_TILE_TYPES, 27, key3, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }

        return total
    }

    /**
     * Exact 34-bit mask of live tile types (`remaining[t] > 0`) that reduce the deficiency
     * of `(ctx.concealed - discardTile)` below [baseDeficiency], reusing the frontiers in [ctx].
     * When [out13] is provided and the returned mask is non-zero, populates [out13] from the
     * already-computed 13-tile frontiers with zero duplicate work.
     */
    fun acceptanceMaskAfterDiscard(
        ctx: DiscardContext,
        discardTile: Int,
        remaining: IntArray,
        baseDeficiency: Int,
        out13: Hand13Context? = null,
    ): Long {
        if (baseDeficiency < 0) return 0L

        val open = ctx.openMelds
        val meldsNeeded = ctx.meldsNeeded
        val s = scratch.get()
        val tryTile = s.tryTile
        val work = s.countsWork
        System.arraycopy(ctx.concealed, 0, work, 0, NUM_TILE_TYPES)
        val oldDiscC = work[discardTile]
        work[discardTile] = oldDiscC - 1

        if (meldsNeeded == 0) {
            collectAcceptanceTilesWithSpecials(work, remaining, open, baseDeficiency, 99, 99, tryTile)
            var mask = 0L
            for (tile in 0 until NUM_TILE_TYPES) {
                if (!tryTile[tile] || remaining[tile] <= 0) continue
                ++work[tile]
                val next = regularDeficiencyFast(work, 0)
                --work[tile]
                if (next < baseDeficiency) mask = mask or (1L shl tile)
            }
            if (out13 != null && mask != 0L) {
                out13.openMelds = open
                out13.meldsNeeded = 0
                System.arraycopy(work, 0, out13.concealed, 0, NUM_TILE_TYPES)
            }
            return mask
        }

        var sp7Total = 0
        var sp7Odd = 0
        var sp7Base = 99
        var sp13Base = 99
        if (open == 0) {
            sp7Total = ctx.sp7Total - 1
            sp7Odd = if ((oldDiscC and 1) == 1) ctx.sp7Odd - 1 else ctx.sp7Odd + 1
            sp7Base = if (sp7Odd == 0) {
                if (sp7Total == 14) -1 else (14 - sp7Total + 1) / 2
            } else {
                (sp7Odd - 1) / 2
            }
            if (ctx.sp13Base <= baseDeficiency + 2) {
                sp13Base = Deficiency.thirteenTerminalsDeficiency(work)
            }
        }

        collectAcceptanceTilesWithSpecials(work, remaining, open, baseDeficiency, sp7Base, sp13Base, tryTile)

        var hasG0 = false
        for (t in 0 until 9) if (tryTile[t]) { hasG0 = true; break }
        var hasG1 = false
        for (t in 9 until 18) if (tryTile[t]) { hasG1 = true; break }
        var hasG2 = false
        for (t in 18 until 27) if (tryTile[t]) { hasG2 = true; break }
        var hasG3 = false
        for (t in 27 until NUM_TILE_TYPES) if (tryTile[t]) { hasG3 = true; break }
        if (!hasG0 && !hasG1 && !hasG2 && !hasG3) return 0L

        val modGroup = if (discardTile < 27) discardTile / 9 else 3
        var key0 = ctx.baseKey0
        var key1 = ctx.baseKey1
        var key2 = ctx.baseKey2
        var key3 = ctx.baseKey3
        var g0 = ctx.baseG0
        var g1 = ctx.baseG1
        var g2 = ctx.baseG2
        var g3 = ctx.baseG3

        when (modGroup) {
            0 -> {
                key0 = if (key0 >= 0 && oldDiscC <= 4) key0 - POW5_SUIT[discardTile] else packSuit9(work, 0)
                g0 = analyzeSuitKey(work, 0, key0)
            }
            1 -> {
                key1 = if (key1 >= 0 && oldDiscC <= 4) key1 - POW5_SUIT[discardTile - 9] else packSuit9(work, 9)
                g1 = analyzeSuitKey(work, 9, key1)
            }
            2 -> {
                key2 = if (key2 >= 0 && oldDiscC <= 4) key2 - POW5_SUIT[discardTile - 18] else packSuit9(work, 18)
                g2 = analyzeSuitKey(work, 18, key2)
            }
            else -> {
                key3 = if (key3 >= 0 && oldDiscC <= 4) key3 - POW5_HONOR[discardTile - 27] else packHonor7(work, 27)
                g3 = analyzeHonorsKey(work, 27, key3)
            }
        }

        val other = s.other
        val maxT = s.maxT

        val g23: IntArray
        val g23Len: Int
        val g01: IntArray
        val g01Len: Int
        if (modGroup <= 1) {
            g23 = ctx.baseG23
            g23Len = ctx.baseG23Len
            g01 = if (out13 != null) out13.g01 else s.g01
            g01Len = if (out13 != null || hasG2 || hasG3) {
                combineFrontiers(g0, g0.size, g1, g1.size, meldsNeeded, maxT, g01)
            } else {
                0
            }
        } else {
            g01 = ctx.baseG01
            g01Len = ctx.baseG01Len
            g23 = if (out13 != null) out13.g23 else s.g23
            g23Len = if (out13 != null || hasG0 || hasG1) {
                combineFrontiers(g2, g2.size, g3, g3.size, meldsNeeded, maxT, g23)
            } else {
                0
            }
        }

        val checkSp7 = open == 0 && sp7Base <= baseDeficiency
        val checkSp13 = open == 0 && sp13Base <= baseDeficiency
        var mask = 0L

        if (hasG0) {
            val otherLen = combineFrontiers(g1, g1.size, g23, g23Len, meldsNeeded, maxT, other)
            mask = mask or sweepGroupAcceptanceMask(
                work, remaining, tryTile, 0, 9, 0, key0, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG1) {
            val otherLen = combineFrontiers(g0, g0.size, g23, g23Len, meldsNeeded, maxT, other)
            mask = mask or sweepGroupAcceptanceMask(
                work, remaining, tryTile, 9, 18, 9, key1, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG2) {
            val otherLen = combineFrontiers(g01, g01Len, g3, g3.size, meldsNeeded, maxT, other)
            mask = mask or sweepGroupAcceptanceMask(
                work, remaining, tryTile, 18, 27, 18, key2, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG3) {
            val otherLen = combineFrontiers(g01, g01Len, g2, g2.size, meldsNeeded, maxT, other)
            mask = mask or sweepGroupAcceptanceMask(
                work, remaining, tryTile, 27, NUM_TILE_TYPES, 27, key3, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }

        if (out13 != null && mask != 0L) {
            out13.openMelds = open
            out13.meldsNeeded = meldsNeeded
            out13.sp7Total = sp7Total
            out13.sp7Odd = sp7Odd
            out13.sp13Base = sp13Base
            out13.key0 = key0
            out13.key1 = key1
            out13.key2 = key2
            out13.key3 = key3
            out13.g0 = g0
            out13.g1 = g1
            out13.g2 = g2
            out13.g3 = g3
            out13.g01Len = g01Len
            out13.g23Len = g23Len
            if (modGroup <= 1) {
                System.arraycopy(g23, 0, out13.g23, 0, g23Len)
            } else {
                System.arraycopy(g01, 0, out13.g01, 0, g01Len)
            }
            System.arraycopy(work, 0, out13.concealed, 0, NUM_TILE_TYPES)
        }

        return mask
    }

    /**
     * Exact 34-bit mask of live tile types (`remaining[t] > 0`) that reduce [player]'s
     * deficiency below [baseDeficiency]. When [out13] is provided and the returned mask
     * is non-zero, populates [out13] from the already-computed frontiers.
     */
    fun acceptanceMaskFast(
        player: PlayerState,
        remaining: IntArray,
        baseDeficiency: Int,
        open: Int,
        out13: Hand13Context? = null,
    ): Long {
        if (baseDeficiency < 0) return 0L

        val meldsNeeded = max(0, 4 - open)
        val s = scratch.get()
        val tryTile = s.tryTile
        val work = s.countsWork
        System.arraycopy(player.concealed, 0, work, 0, NUM_TILE_TYPES)

        if (meldsNeeded == 0) {
            collectAcceptanceTilesWithSpecials(work, remaining, open, baseDeficiency, 99, 99, tryTile)
            var mask = 0L
            for (tile in 0 until NUM_TILE_TYPES) {
                if (!tryTile[tile] || remaining[tile] <= 0) continue
                ++work[tile]
                val next = regularDeficiencyFast(work, 0)
                --work[tile]
                if (next < baseDeficiency) mask = mask or (1L shl tile)
            }
            if (out13 != null && mask != 0L) {
                out13.openMelds = open
                out13.meldsNeeded = 0
                System.arraycopy(work, 0, out13.concealed, 0, NUM_TILE_TYPES)
            }
            return mask
        }

        var sp7Total = 0
        var sp7Odd = 0
        var sp7Base = 99
        var sp13Base = 99
        if (open == 0) {
            for (t in 0 until NUM_TILE_TYPES) {
                val n = work[t]
                sp7Total += n
                if ((n and 1) == 1) ++sp7Odd
            }
            sp7Base = if (sp7Odd == 0) {
                if (sp7Total == 14) -1 else (14 - sp7Total + 1) / 2
            } else {
                (sp7Odd - 1) / 2
            }
            sp13Base = Deficiency.thirteenTerminalsDeficiency(work)
        }

        collectAcceptanceTilesWithSpecials(work, remaining, open, baseDeficiency, sp7Base, sp13Base, tryTile)

        var hasG0 = false
        for (t in 0 until 9) if (tryTile[t]) { hasG0 = true; break }
        var hasG1 = false
        for (t in 9 until 18) if (tryTile[t]) { hasG1 = true; break }
        var hasG2 = false
        for (t in 18 until 27) if (tryTile[t]) { hasG2 = true; break }
        var hasG3 = false
        for (t in 27 until NUM_TILE_TYPES) if (tryTile[t]) { hasG3 = true; break }
        if (!hasG0 && !hasG1 && !hasG2 && !hasG3) return 0L

        val key0 = packSuit9(work, 0)
        val key1 = packSuit9(work, 9)
        val key2 = packSuit9(work, 18)
        val key3 = packHonor7(work, 27)
        val g0 = analyzeSuitKey(work, 0, key0)
        val g1 = analyzeSuitKey(work, 9, key1)
        val g2 = analyzeSuitKey(work, 18, key2)
        val g3 = analyzeHonorsKey(work, 27, key3)

        val g01 = if (out13 != null) out13.g01 else s.g01
        val g23 = if (out13 != null) out13.g23 else s.g23
        val other = s.other
        val maxT = s.maxT

        val g23Len = if (out13 != null || hasG0 || hasG1) {
            combineFrontiers(g2, g2.size, g3, g3.size, meldsNeeded, maxT, g23)
        } else {
            0
        }
        val g01Len = if (out13 != null || hasG2 || hasG3) {
            combineFrontiers(g0, g0.size, g1, g1.size, meldsNeeded, maxT, g01)
        } else {
            0
        }

        val checkSp7 = open == 0 && sp7Base <= baseDeficiency
        val checkSp13 = open == 0 && sp13Base <= baseDeficiency
        var mask = 0L

        if (hasG0) {
            val otherLen = combineFrontiers(g1, g1.size, g23, g23Len, meldsNeeded, maxT, other)
            mask = mask or sweepGroupAcceptanceMask(
                work, remaining, tryTile, 0, 9, 0, key0, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG1) {
            val otherLen = combineFrontiers(g0, g0.size, g23, g23Len, meldsNeeded, maxT, other)
            mask = mask or sweepGroupAcceptanceMask(
                work, remaining, tryTile, 9, 18, 9, key1, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG2) {
            val otherLen = combineFrontiers(g01, g01Len, g3, g3.size, meldsNeeded, maxT, other)
            mask = mask or sweepGroupAcceptanceMask(
                work, remaining, tryTile, 18, 27, 18, key2, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG3) {
            val otherLen = combineFrontiers(g01, g01Len, g2, g2.size, meldsNeeded, maxT, other)
            mask = mask or sweepGroupAcceptanceMask(
                work, remaining, tryTile, 27, NUM_TILE_TYPES, 27, key3, meldsNeeded, baseDeficiency,
                other, otherLen, checkSp7, sp7Total, sp7Odd, checkSp13,
            )
        }

        if (out13 != null && mask != 0L) {
            out13.openMelds = open
            out13.meldsNeeded = meldsNeeded
            out13.sp7Total = sp7Total
            out13.sp7Odd = sp7Odd
            out13.sp13Base = sp13Base
            out13.key0 = key0
            out13.key1 = key1
            out13.key2 = key2
            out13.key3 = key3
            out13.g0 = g0
            out13.g1 = g1
            out13.g2 = g2
            out13.g3 = g3
            out13.g01Len = g01Len
            out13.g23Len = g23Len
            System.arraycopy(work, 0, out13.concealed, 0, NUM_TILE_TYPES)
        }

        return mask
    }

    /**
     * Exact 34-bit mask of discard tiles `d2 != addTile` such that `(h13 + addTile - d2)`
     * has deficiency `<= 0` (tenpai). Reuses the 3 unmodified groups and untouched half-pair
     * in [h13] with O(1) base-5 key deltas and early break on the first tenpai partition.
     */
    fun tenpaiDiscardMaskAfterAdd(h13: Hand13Context, addTile: Int): Long {
        val open = h13.openMelds
        val meldsNeeded = h13.meldsNeeded
        val work = h13.concealed
        val oldAddC = work[addTile]
        work[addTile] = oldAddC + 1

        if (meldsNeeded == 0) {
            var mask = 0L
            for (d2 in 0 until NUM_TILE_TYPES) {
                if (d2 == addTile || work[d2] <= 0) continue
                --work[d2]
                if (regularDeficiencyFast(work, 0) <= 0) mask = mask or (1L shl d2)
                ++work[d2]
            }
            work[addTile] = oldAddC
            return mask
        }

        val isClosed = open == 0
        var sp7Total = 0
        var sp7Odd = 0
        var checkSp13 = false
        if (isClosed) {
            sp7Total = h13.sp7Total + 1
            sp7Odd = if ((oldAddC and 1) == 1) h13.sp7Odd - 1 else h13.sp7Odd + 1
            if (h13.sp13Base <= 2) {
                checkSp13 = Deficiency.thirteenTerminalsDeficiency(work) <= 1
            }
        }

        val addGroup = if (addTile < 27) addTile / 9 else 3
        var k0 = h13.key0
        var k1 = h13.key1
        var k2 = h13.key2
        var k3 = h13.key3
        var g0 = h13.g0
        var g1 = h13.g1
        var g2 = h13.g2
        var g3 = h13.g3

        when (addGroup) {
            0 -> {
                k0 = if (k0 >= 0 && oldAddC < 4) k0 + POW5_SUIT[addTile] else packSuit9(work, 0)
                g0 = analyzeSuitKey(work, 0, k0)
            }
            1 -> {
                k1 = if (k1 >= 0 && oldAddC < 4) k1 + POW5_SUIT[addTile - 9] else packSuit9(work, 9)
                g1 = analyzeSuitKey(work, 9, k1)
            }
            2 -> {
                k2 = if (k2 >= 0 && oldAddC < 4) k2 + POW5_SUIT[addTile - 18] else packSuit9(work, 18)
                g2 = analyzeSuitKey(work, 18, k2)
            }
            else -> {
                k3 = if (k3 >= 0 && oldAddC < 4) k3 + POW5_HONOR[addTile - 27] else packHonor7(work, 27)
                g3 = analyzeHonorsKey(work, 27, k3)
            }
        }

        val hasG0 = if (addGroup == 0) {
            var found = false
            for (t in 0 until 9) if (t != addTile && work[t] > 0) { found = true; break }
            found
        } else {
            k0 != 0
        }
        val hasG1 = if (addGroup == 1) {
            var found = false
            for (t in 9 until 18) if (t != addTile && work[t] > 0) { found = true; break }
            found
        } else {
            k1 != 0
        }
        val hasG2 = if (addGroup == 2) {
            var found = false
            for (t in 18 until 27) if (t != addTile && work[t] > 0) { found = true; break }
            found
        } else {
            k2 != 0
        }
        val hasG3 = if (addGroup == 3) {
            var found = false
            for (t in 27 until NUM_TILE_TYPES) if (t != addTile && work[t] > 0) { found = true; break }
            found
        } else {
            k3 != 0
        }

        val other = h13.otherWork
        val maxT = h13.maxTWork
        val g23: IntArray
        val g23Len: Int
        val g01: IntArray
        val g01Len: Int
        if (addGroup <= 1) {
            g23 = h13.g23
            g23Len = h13.g23Len
            g01 = h13.g01Work
            g01Len = if (hasG2 || hasG3) {
                combineFrontiers(g0, g0.size, g1, g1.size, meldsNeeded, maxT, g01)
            } else {
                0
            }
        } else {
            g01 = h13.g01
            g01Len = h13.g01Len
            g23 = h13.g23Work
            g23Len = if (hasG0 || hasG1) {
                combineFrontiers(g2, g2.size, g3, g3.size, meldsNeeded, maxT, g23)
            } else {
                0
            }
        }

        var mask = 0L
        if (hasG0) {
            val otherLen = combineFrontiers(g1, g1.size, g23, g23Len, meldsNeeded, maxT, other)
            mask = mask or sweepGroupTenpaiDiscardMask(
                work, addTile, 0, 9, 0, k0, meldsNeeded, isClosed,
                other, otherLen, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG1) {
            val otherLen = combineFrontiers(g0, g0.size, g23, g23Len, meldsNeeded, maxT, other)
            mask = mask or sweepGroupTenpaiDiscardMask(
                work, addTile, 9, 18, 9, k1, meldsNeeded, isClosed,
                other, otherLen, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG2) {
            val otherLen = combineFrontiers(g01, g01Len, g3, g3.size, meldsNeeded, maxT, other)
            mask = mask or sweepGroupTenpaiDiscardMask(
                work, addTile, 18, 27, 18, k2, meldsNeeded, isClosed,
                other, otherLen, sp7Total, sp7Odd, checkSp13,
            )
        }
        if (hasG3) {
            val otherLen = combineFrontiers(g01, g01Len, g2, g2.size, meldsNeeded, maxT, other)
            mask = mask or sweepGroupTenpaiDiscardMask(
                work, addTile, 27, NUM_TILE_TYPES, 27, k3, meldsNeeded, isClosed,
                other, otherLen, sp7Total, sp7Odd, checkSp13,
            )
        }
        work[addTile] = oldAddC
        return mask
    }

    private fun sweepGroupTenpaiDiscardMask(
        work: IntArray,
        skipTile: Int,
        startTile: Int,
        endTile: Int,
        groupBase: Int,
        baseKey: Int,
        meldsNeeded: Int,
        isClosed: Boolean,
        other: IntArray,
        otherLen: Int,
        sp7Total: Int,
        sp7Odd: Int,
        checkSp13: Boolean,
    ): Long {
        var mask = 0L
        val isHonorGroup = groupBase == 27
        val pow5 = if (isHonorGroup) POW5_HONOR else POW5_SUIT
        val partCache = if (isHonorGroup) honorPartCache else suitPartCache

        for (tile in startTile until endTile) {
            if (tile == skipTile) continue
            val oldC = work[tile]
            if (oldC <= 0) continue

            if (isClosed) {
                val newOdd = if ((oldC and 1) == 1) sp7Odd - 1 else sp7Odd + 1
                val newTotal = sp7Total - 1
                val newSp7 = if (newOdd == 0) {
                    if (newTotal == 14) -1 else (14 - newTotal + 1) / 2
                } else {
                    (newOdd - 1) / 2
                }
                if (newSp7 <= 0) {
                    mask = mask or (1L shl tile)
                    continue
                }
                if (checkSp13) {
                    work[tile] = oldC - 1
                    val hit13 = Deficiency.thirteenTerminalsDeficiency(work) <= 0
                    work[tile] = oldC
                    if (hit13) {
                        mask = mask or (1L shl tile)
                        continue
                    }
                }
            }

            val gNew = if (baseKey >= 0 && oldC <= 4) {
                val newKey = baseKey - pow5[tile - groupBase]
                partCache.get(newKey) ?: run {
                    work[tile] = oldC - 1
                    val computed = partCache.getOrPut(newKey) {
                        if (isHonorGroup) computeHonorParts(work, 27) else computeSuitParts(work, groupBase)
                    }
                    work[tile] = oldC
                    computed
                }
            } else {
                work[tile] = oldC - 1
                val computed = if (isHonorGroup) analyzeHonors(work, 27) else analyzeSuit(work, groupBase)
                work[tile] = oldC
                computed
            }

            var isTenpai = false
            outer@ for (iNew in gNew.indices) {
                val pn = gNew[iNew]
                val mn = partMelds(pn)
                val tn = partTatsu(pn)
                val hn = partHeads(pn)
                for (iO in 0 until otherLen) {
                    val po = other[iO]
                    if (scoreParts(
                            mn + partMelds(po),
                            tn + partTatsu(po),
                            hn + partHeads(po),
                            meldsNeeded,
                        ) <= 0
                    ) {
                        isTenpai = true
                        break@outer
                    }
                }
            }
            if (isTenpai) mask = mask or (1L shl tile)
        }
        return mask
    }

    private fun sweepGroupDiscardDef(
        work: IntArray,
        outDefs: IntArray,
        startTile: Int,
        endTile: Int,
        groupBase: Int,
        baseKey: Int,
        meldsNeeded: Int,
        isClosed: Boolean,
        other: IntArray,
        otherLen: Int,
        sp7Total: Int,
        sp7Odd: Int,
        sp13Base: Int,
    ) {
        val isHonorGroup = groupBase == 27
        val pow5 = if (isHonorGroup) POW5_HONOR else POW5_SUIT
        val partCache = if (isHonorGroup) honorPartCache else suitPartCache

        for (tile in startTile until endTile) {
            val oldC = work[tile]
            if (oldC <= 0) continue

            // O(1) incremental base-5 key update on cache hit.
            val gNew = if (baseKey >= 0 && oldC <= 4) {
                val newKey = baseKey - pow5[tile - groupBase]
                partCache.get(newKey) ?: run {
                    work[tile] = oldC - 1
                    val computed = partCache.getOrPut(newKey) {
                        if (isHonorGroup) computeHonorParts(work, 27) else computeSuitParts(work, groupBase)
                    }
                    work[tile] = oldC
                    computed
                }
            } else {
                work[tile] = oldC - 1
                val computed = if (isHonorGroup) analyzeHonors(work, 27) else analyzeSuit(work, groupBase)
                work[tile] = oldC
                computed
            }

            var best = meldsNeeded * 2
            outer@ for (iNew in gNew.indices) {
                val pn = gNew[iNew]
                val mn = partMelds(pn)
                val tn = partTatsu(pn)
                val hn = partHeads(pn)
                for (iO in 0 until otherLen) {
                    val po = other[iO]
                    val sc = scoreParts(
                        mn + partMelds(po),
                        tn + partTatsu(po),
                        hn + partHeads(po),
                        meldsNeeded,
                    )
                    if (sc < best) {
                        best = sc
                        if (best <= -1) break@outer
                    }
                }
            }

            if (isClosed) {
                val newOdd = if ((oldC and 1) == 1) sp7Odd - 1 else sp7Odd + 1
                val newTotal = sp7Total - 1
                val newSp7 = if (newOdd == 0) {
                    if (newTotal == 14) -1 else (14 - newTotal + 1) / 2
                } else {
                    (newOdd - 1) / 2
                }
                if (newSp7 < best) best = newSp7
                if (sp13Base < best) {
                    work[tile] = oldC - 1
                    val newSp13 = Deficiency.thirteenTerminalsDeficiency(work)
                    work[tile] = oldC
                    if (newSp13 < best) best = newSp13
                }
            }

            outDefs[tile] = best
        }
    }

    private fun combineFrontiers(
        a: IntArray,
        aLen: Int,
        b: IntArray,
        bLen: Int,
        meldsNeeded: Int,
        maxT: IntArray,
        out: IntArray,
    ): Int {
        for (i in 0 until 10) maxT[i] = -1
        for (ia in 0 until aLen) {
            val pa = a[ia]
            val ma = partMelds(pa)
            val ta = partTatsu(pa)
            val ha = partHeads(pa)
            for (ib in 0 until bLen) {
                val pb = b[ib]
                var m = ma + partMelds(pb)
                if (m > meldsNeeded) m = meldsNeeded
                var t = ta + partTatsu(pb)
                var h = ha + partHeads(pb)
                if (h > 1) {
                    t += h - 1
                    h = 1
                }
                val idx = (m shl 1) or h
                if (t > maxT[idx]) maxT[idx] = t
            }
        }
        var len = 0
        for (idx in 0 until 10) {
            val t = maxT[idx]
            if (t >= 0) {
                out[len++] = packPart(idx ushr 1, t, idx and 1)
            }
        }
        return len
    }

    private fun sweepGroupAcceptance(
        work: IntArray,
        remaining: IntArray,
        tryTile: BooleanArray,
        startTile: Int,
        endTile: Int,
        groupBase: Int,
        baseKey: Int,
        meldsNeeded: Int,
        baseDeficiency: Int,
        other: IntArray,
        otherLen: Int,
        checkSp7: Boolean,
        sp7Total: Int,
        sp7Odd: Int,
        checkSp13: Boolean,
    ): Int {
        var total = 0
        val isHonorGroup = groupBase == 27
        val pow5 = if (isHonorGroup) POW5_HONOR else POW5_SUIT
        val partCache = if (isHonorGroup) honorPartCache else suitPartCache

        for (tile in startTile until endTile) {
            if (!tryTile[tile]) continue
            val avail = remaining[tile]
            if (avail <= 0) continue

            val oldC = work[tile]
            if (checkSp7) {
                val newOdd = if ((oldC and 1) == 1) sp7Odd - 1 else sp7Odd + 1
                val newSp7 = if (newOdd == 0) {
                    if (sp7Total + 1 == 14) -1 else (14 - (sp7Total + 1) + 1) / 2
                } else {
                    (newOdd - 1) / 2
                }
                if (newSp7 < baseDeficiency) {
                    total += avail
                    continue
                }
            }

            if (checkSp13) {
                work[tile] = oldC + 1
                val hit13 = Deficiency.thirteenTerminalsDeficiency(work) < baseDeficiency
                work[tile] = oldC
                if (hit13) {
                    total += avail
                    continue
                }
            }

            // O(1) incremental base-5 key update on cache hit (no 9-element repack or array write).
            val gNew = if (baseKey >= 0 && oldC < 4) {
                val newKey = baseKey + pow5[tile - groupBase]
                partCache.get(newKey) ?: run {
                    work[tile] = oldC + 1
                    val computed = partCache.getOrPut(newKey) {
                        if (isHonorGroup) computeHonorParts(work, 27) else computeSuitParts(work, groupBase)
                    }
                    work[tile] = oldC
                    computed
                }
            } else {
                work[tile] = oldC + 1
                val computed = if (isHonorGroup) analyzeHonors(work, 27) else analyzeSuit(work, groupBase)
                work[tile] = oldC
                computed
            }

            var improved = false
            outer@ for (iNew in gNew.indices) {
                val pn = gNew[iNew]
                val mn = partMelds(pn)
                val tn = partTatsu(pn)
                val hn = partHeads(pn)
                for (iO in 0 until otherLen) {
                    val po = other[iO]
                    if (scoreParts(
                            mn + partMelds(po),
                            tn + partTatsu(po),
                            hn + partHeads(po),
                            meldsNeeded,
                        ) < baseDeficiency
                    ) {
                        improved = true
                        break@outer
                    }
                }
            }

            if (improved) total += avail
        }
        return total
    }

    private fun sweepGroupAcceptanceMask(
        work: IntArray,
        remaining: IntArray,
        tryTile: BooleanArray,
        startTile: Int,
        endTile: Int,
        groupBase: Int,
        baseKey: Int,
        meldsNeeded: Int,
        baseDeficiency: Int,
        other: IntArray,
        otherLen: Int,
        checkSp7: Boolean,
        sp7Total: Int,
        sp7Odd: Int,
        checkSp13: Boolean,
    ): Long {
        var mask = 0L
        val isHonorGroup = groupBase == 27
        val pow5 = if (isHonorGroup) POW5_HONOR else POW5_SUIT
        val partCache = if (isHonorGroup) honorPartCache else suitPartCache

        for (tile in startTile until endTile) {
            if (!tryTile[tile] || remaining[tile] <= 0) continue

            val oldC = work[tile]
            if (checkSp7) {
                val newOdd = if ((oldC and 1) == 1) sp7Odd - 1 else sp7Odd + 1
                val newSp7 = if (newOdd == 0) {
                    if (sp7Total + 1 == 14) -1 else (14 - (sp7Total + 1) + 1) / 2
                } else {
                    (newOdd - 1) / 2
                }
                if (newSp7 < baseDeficiency) {
                    mask = mask or (1L shl tile)
                    continue
                }
            }

            if (checkSp13) {
                work[tile] = oldC + 1
                val hit13 = Deficiency.thirteenTerminalsDeficiency(work) < baseDeficiency
                work[tile] = oldC
                if (hit13) {
                    mask = mask or (1L shl tile)
                    continue
                }
            }

            val gNew = if (baseKey >= 0 && oldC < 4) {
                val newKey = baseKey + pow5[tile - groupBase]
                partCache.get(newKey) ?: run {
                    work[tile] = oldC + 1
                    val computed = partCache.getOrPut(newKey) {
                        if (isHonorGroup) computeHonorParts(work, 27) else computeSuitParts(work, groupBase)
                    }
                    work[tile] = oldC
                    computed
                }
            } else {
                work[tile] = oldC + 1
                val computed = if (isHonorGroup) analyzeHonors(work, 27) else analyzeSuit(work, groupBase)
                work[tile] = oldC
                computed
            }

            var improved = false
            outer@ for (iNew in gNew.indices) {
                val pn = gNew[iNew]
                val mn = partMelds(pn)
                val tn = partTatsu(pn)
                val hn = partHeads(pn)
                for (iO in 0 until otherLen) {
                    val po = other[iO]
                    if (scoreParts(
                            mn + partMelds(po),
                            tn + partTatsu(po),
                            hn + partHeads(po),
                            meldsNeeded,
                        ) < baseDeficiency
                    ) {
                        improved = true
                        break@outer
                    }
                }
            }

            if (improved) mask = mask or (1L shl tile)
        }
        return mask
    }

    // --- private --------------------------------------------------------

    private fun pushPartPareto(buf: IntBuf, melds: Int, tatsu: Int, heads: Int) {
        val packed = packPart(melds, tatsu, heads)
        var n = buf.size
        val a = buf.arr
        var i = 0
        while (i < n) {
            val e = a[i]
            val em = partMelds(e)
            val et = partTatsu(e)
            val eh = partHeads(e)
            if (em >= melds && et >= tatsu && eh >= heads) return
            if (melds >= em && tatsu >= et && heads >= eh) {
                a[i] = a[--n]
                continue
            }
            i++
        }
        buf.size = n
        buf.add(packed)
    }

    private fun suitDfs(
        c: IntArray,
        posIn: Int,
        melds: Int,
        tatsu: Int,
        heads: Int,
        out: IntBuf,
    ) {
        var pos = posIn
        while (pos < 9 && c[pos] == 0) ++pos
        if (pos >= 9) {
            pushPartPareto(out, melds, tatsu, heads)
            return
        }

        if (c[pos] >= 3) {
            c[pos] -= 3
            suitDfs(c, pos, melds + 1, tatsu, heads, out)
            c[pos] += 3
        }

        if (pos <= 6 && c[pos] > 0 && c[pos + 1] > 0 && c[pos + 2] > 0) {
            --c[pos]
            --c[pos + 1]
            --c[pos + 2]
            suitDfs(c, pos, melds + 1, tatsu, heads, out)
            ++c[pos]
            ++c[pos + 1]
            ++c[pos + 2]
        }

        if (c[pos] >= 2) {
            c[pos] -= 2
            suitDfs(c, pos, melds, tatsu, heads + 1, out)
            suitDfs(c, pos, melds, tatsu + 1, heads, out)
            c[pos] += 2
        }

        if (pos <= 7 && c[pos] > 0 && c[pos + 1] > 0) {
            --c[pos]
            --c[pos + 1]
            suitDfs(c, pos, melds, tatsu + 1, heads, out)
            ++c[pos]
            ++c[pos + 1]
        }

        if (pos <= 6 && c[pos] > 0 && c[pos + 2] > 0) {
            --c[pos]
            --c[pos + 2]
            suitDfs(c, pos, melds, tatsu + 1, heads, out)
            ++c[pos]
            ++c[pos + 2]
        }

        --c[pos]
        suitDfs(c, pos, melds, tatsu, heads, out)
        ++c[pos]
    }

    private fun honorDfs(
        c: IntArray,
        posIn: Int,
        melds: Int,
        tatsu: Int,
        heads: Int,
        out: IntBuf,
    ) {
        var pos = posIn
        while (pos < 7 && c[pos] == 0) ++pos
        if (pos >= 7) {
            pushPartPareto(out, melds, tatsu, heads)
            return
        }

        if (c[pos] >= 3) {
            c[pos] -= 3
            honorDfs(c, pos, melds + 1, tatsu, heads, out)
            c[pos] += 3
        }
        if (c[pos] >= 2) {
            c[pos] -= 2
            honorDfs(c, pos, melds, tatsu, heads + 1, out)
            honorDfs(c, pos, melds, tatsu + 1, heads, out)
            c[pos] += 2
        }
        --c[pos]
        honorDfs(c, pos, melds, tatsu, heads, out)
        ++c[pos]
    }

    /** Base-5 pack of 9 suit counts (`0..5^9-1`), or `-1` if any count is outside `0..4`. */
    private fun packSuit9(counts: IntArray, base: Int): Int {
        var p = 0
        for (i in 0 until 9) {
            val c = counts[base + i]
            if (c < 0 || c > 4) return -1
            p = p * 5 + c
        }
        return p
    }

    /** Base-5 pack of 7 honor counts (`0..5^7-1`), or `-1` if any count is outside `0..4`. */
    private fun packHonor7(counts: IntArray, base: Int): Int {
        var p = 0
        for (i in 0 until 7) {
            val c = counts[base + i]
            if (c < 0 || c > 4) return -1
            p = p * 5 + c
        }
        return p
    }

    private fun computeSuitParts(counts: IntArray, base: Int): IntArray {
        val work = IntArray(9) { counts[base + it] }
        val out = IntBuf(16)
        suitDfs(work, 0, 0, 0, 0, out)
        if (out.size == 0) out.add(0)
        return out.toIntArray()
    }

    private fun computeHonorParts(counts: IntArray, base: Int): IntArray {
        val work = IntArray(7) { counts[base + it] }
        val out = IntBuf(8)
        honorDfs(work, 0, 0, 0, 0, out)
        if (out.size == 0) out.add(0)
        return out.toIntArray()
    }

    private fun analyzeSuitKey(counts: IntArray, base: Int, key: Int): IntArray {
        if (key < 0) return computeSuitParts(counts, base)
        suitPartCache.get(key)?.let { return it }
        return suitPartCache.getOrPut(key) { computeSuitParts(counts, base) }
    }

    private fun analyzeHonorsKey(counts: IntArray, base: Int, key: Int): IntArray {
        if (key < 0) return computeHonorParts(counts, base)
        honorPartCache.get(key)?.let { return it }
        return honorPartCache.getOrPut(key) { computeHonorParts(counts, base) }
    }

    private fun analyzeSuit(counts: IntArray, base: Int): IntArray =
        analyzeSuitKey(counts, base, packSuit9(counts, base))

    private fun analyzeHonors(counts: IntArray, base: Int): IntArray =
        analyzeHonorsKey(counts, base, packHonor7(counts, base))

    private fun scoreParts(melds: Int, tatsuIn: Int, headsIn: Int, meldsNeeded: Int): Int {
        var h = headsIn
        var t = tatsuIn
        if (h > 1) {
            t += h - 1
            h = 1
        }
        val hasPair = h > 0
        var complete = melds
        if (complete > meldsNeeded) complete = meldsNeeded
        var usable = t
        if (complete + usable > meldsNeeded) usable = meldsNeeded - complete
        if (usable < 0) usable = 0
        return meldsNeeded * 2 - complete * 2 - usable - if (hasPair) 1 else 0
    }

    private fun regularFromParts(counts: IntArray, meldsNeeded: Int): Int {
        val g0 = analyzeSuit(counts, 0)
        val g1 = analyzeSuit(counts, 9)
        val g2 = analyzeSuit(counts, 18)
        val g3 = analyzeHonors(counts, 27)

        var best = meldsNeeded * 2
        for (i0 in g0.indices) {
            val p0 = g0[i0]
            val m0 = partMelds(p0)
            val t0 = partTatsu(p0)
            val h0 = partHeads(p0)
            for (i1 in g1.indices) {
                val p1 = g1[i1]
                val m1 = m0 + partMelds(p1)
                val t1 = t0 + partTatsu(p1)
                val h1 = h0 + partHeads(p1)
                for (i2 in g2.indices) {
                    val p2 = g2[i2]
                    val m2 = m1 + partMelds(p2)
                    val t2 = t1 + partTatsu(p2)
                    val h2 = h1 + partHeads(p2)
                    for (i3 in g3.indices) {
                        val p3 = g3[i3]
                        val sc = scoreParts(
                            m2 + partMelds(p3),
                            t2 + partTatsu(p3),
                            h2 + partHeads(p3),
                            meldsNeeded,
                        )
                        if (sc < best) {
                            best = sc
                            if (best <= -1) return -1
                        }
                    }
                }
            }
        }
        return best
    }

    private fun collectAcceptanceTiles(
        player: PlayerState,
        remaining: IntArray,
        base: Int,
        tryTile: BooleanArray,
    ) {
        val open = Deficiency.countOpenMelds(player)
        var sp7 = 99
        var sp13 = 99
        if (open == 0) {
            sp7 = Deficiency.sevenPairsDeficiency(player.concealed)
            sp13 = Deficiency.thirteenTerminalsDeficiency(player.concealed)
        }
        collectAcceptanceTilesWithSpecials(player.concealed, remaining, open, base, sp7, sp13, tryTile)
    }

    private fun collectAcceptanceTilesWithSpecials(
        concealed: IntArray,
        remaining: IntArray,
        open: Int,
        base: Int,
        sp7: Int,
        sp13: Int,
        tryTile: BooleanArray,
    ) {
        tryTile.fill(false)

        for (t in 0 until NUM_TILE_TYPES) {
            if (concealed[t] <= 0) continue
            tryTile[t] = true
            if (t < 27) {
                val rank = t % 9
                val baseSuit = t - rank
                if (rank >= 1) tryTile[baseSuit + rank - 1] = true
                if (rank <= 7) tryTile[baseSuit + rank + 1] = true
                if (rank >= 2) tryTile[baseSuit + rank - 2] = true
                if (rank <= 6) tryTile[baseSuit + rank + 2] = true
            }
        }

        if (open == 0 && sp7 <= base + 2) {
            tryTile.fill(true)
        } else if (open == 0 && sp13 <= base + 2) {
            // Fixed terminals set (no per-call allocation).
            tryTile[0] = true
            tryTile[8] = true
            tryTile[9] = true
            tryTile[17] = true
            tryTile[18] = true
            tryTile[26] = true
            for (t in 27 until 34) tryTile[t] = true
        }

        for (t in 0 until NUM_TILE_TYPES) {
            if (remaining[t] <= 0) tryTile[t] = false
        }
    }
}
