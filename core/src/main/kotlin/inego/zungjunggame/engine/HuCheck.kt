package inego.zungjunggame.engine

/** Hand-shape decomposition utilities for regular and special hands. */
object HuCheck {
    enum class SetType {
        Pung,
        Chow,
    }

    /**
     * A concealed set extracted during decomposition.
     * - For pung: [baseTile] is the tile type of the pung.
     * - For chow: [baseTile] is the leftmost tile of the chow.
     */
    data class ConcealedSet(
        val type: SetType = SetType.Pung,
        val baseTile: Int = -1,
    )

    data class DecompositionTraversal(
        val onSetEnter: ((ConcealedSet) -> Unit)? = null,
        val onSetExit: ((ConcealedSet) -> Unit)? = null,
        val onLeaf: ((sets: List<ConcealedSet>, pairTile: Int) -> Unit)? = null,
    )


    fun traverseDecompositions(
        counts: IntArray,
        setsNeeded: Int,
        traversal: DecompositionTraversal,
    ): Boolean {
        if (setsNeeded !in 0..4) return false
        var found = false
        val working = counts.copyOf()
        val currentSets = ArrayList<ConcealedSet>(setsNeeded)
        var pairTile = -1

        collectDecompositions(
            working,
            pos = 0,
            setsNeeded = setsNeeded,
            needPair = true,
            currentSets = currentSets,
            getPair = { pairTile },
            setPair = { pairTile = it },
            onSetEnter = { set -> traversal.onSetEnter?.invoke(set) },
            onSetExit = { set -> traversal.onSetExit?.invoke(set) },
            onLeaf = {
                found = true
                traversal.onLeaf?.invoke(currentSets, pairTile)
            },
        )
        return found
    }

    fun canDecompose(counts: IntArray, setsNeeded: Int): Boolean {
        if (setsNeeded !in 0..4) return false
        var s0 = 0
        for (i in 0 until 9) {
            val c = counts[i]
            if (c < 0) return false
            s0 += c
        }
        var s1 = 0
        for (i in 9 until 18) {
            val c = counts[i]
            if (c < 0) return false
            s1 += c
        }
        var s2 = 0
        for (i in 18 until 27) {
            val c = counts[i]
            if (c < 0) return false
            s2 += c
        }
        var s3 = 0
        for (i in 27 until NUM_TILE_TYPES) {
            val c = counts[i]
            if (c < 0) return false
            s3 += c
        }
        val total = s0 + s1 + s2 + s3
        if (total != setsNeeded * 3 + 2) return false

        val m0 = s0 % 3
        val m1 = s1 % 3
        val m2 = s2 % 3
        val m3 = s3 % 3
        if (m0 == 1 || m1 == 1 || m2 == 1 || m3 == 1) return false
        // Exactly one group must hold the pair (sum % 3 == 2).
        var pairGroups = 0
        if (m0 == 2) pairGroups++
        if (m1 == 2) pairGroups++
        if (m2 == 2) pairGroups++
        if (m3 == 2) pairGroups++
        if (pairGroups != 1) return false

        // Honors (no chows): every non-zero tile must be 3 (or 2 once if pair is in honors).
        if (s3 > 0) {
            var pairs = 0
            for (i in 27 until NUM_TILE_TYPES) {
                val c = counts[i]
                if (c == 0) continue
                val rem = c % 3
                if (rem == 1) return false
                if (rem == 2) {
                    pairs++
                    if (pairs > 1) return false
                }
            }
            if ((m3 == 2) != (pairs == 1)) return false
        }

        if (s0 > 0 && !(if (m0 == 2) canDecomposeSuitWithPair(counts, 0) else canDecomposeSuitNoPair(counts, 0))) {
            return false
        }
        if (s1 > 0 && !(if (m1 == 2) canDecomposeSuitWithPair(counts, 9) else canDecomposeSuitNoPair(counts, 9))) {
            return false
        }
        if (s2 > 0 && !(if (m2 == 2) canDecomposeSuitWithPair(counts, 18) else canDecomposeSuitNoPair(counts, 18))) {
            return false
        }
        return true
    }

    /**
     * Returns a 34-bit mask of all live tiles `y` (`remaining[y] > 0`) that complete a legal
     * winning hand (regular decomposition, plus Seven Pairs and Thirteen Terminals when
     * [isClosed] is true) when added to the 13-tile-equivalent [counts] needing [setsNeeded]
     * concealed sets.
     *
     * Equivalent to testing `remaining[y] > 0 && (canDecompose(counts + y, setsNeeded) ||
     * (isClosed && (isSevenPairsHand(counts + y) || isThirteenTerminalsHand(counts + y))))`
     * for all `0..33`, but decomposes unmodified groups once instead of per candidate tile.
     *
     * Seven Pairs additionally requires [setsNeeded] `== 4`: it is a fully concealed hand
     * with no melds at all, so `isClosed` with fewer sets still needed can never reach it.
     */
    fun winningWaitMask(
        counts: IntArray,
        remaining: IntArray,
        setsNeeded: Int,
        isClosed: Boolean,
    ): Long {
        if (setsNeeded !in 0..4) return 0L

        var s0 = 0
        var s1 = 0
        var s2 = 0
        var s3 = 0
        var sp7Odd = 0
        var sp7OddTile = -1
        for (i in 0 until 9) {
            val c = counts[i]
            if (c < 0) return 0L
            s0 += c
            if ((c and 1) == 1) {
                sp7Odd++
                sp7OddTile = i
            }
        }
        for (i in 9 until 18) {
            val c = counts[i]
            if (c < 0) return 0L
            s1 += c
            if ((c and 1) == 1) {
                sp7Odd++
                sp7OddTile = i
            }
        }
        for (i in 18 until 27) {
            val c = counts[i]
            if (c < 0) return 0L
            s2 += c
            if ((c and 1) == 1) {
                sp7Odd++
                sp7OddTile = i
            }
        }
        for (i in 27 until NUM_TILE_TYPES) {
            val c = counts[i]
            if (c < 0) return 0L
            s3 += c
            if ((c and 1) == 1) {
                sp7Odd++
                sp7OddTile = i
            }
        }

        val total = s0 + s1 + s2 + s3
        if (total != setsNeeded * 3 + 1) return 0L

        var mask = 0L

        // Regular waits via group-sum mod 3 signature.
        val m0 = s0 % 3
        val m1 = s1 % 3
        val m2 = s2 % 3
        val m3 = s3 % 3
        val c1 = (if (m0 == 1) 1 else 0) + (if (m1 == 1) 1 else 0) +
            (if (m2 == 1) 1 else 0) + (if (m3 == 1) 1 else 0)
        val c2 = (if (m0 == 2) 1 else 0) + (if (m1 == 2) 1 else 0) +
            (if (m2 == 2) 1 else 0) + (if (m3 == 2) 1 else 0)

        if (c1 == 1 && c2 == 0) {
            // Exactly one group has sum % 3 == 1; all other groups have sum % 3 == 0 (no pair).
            val g = when {
                m0 == 1 -> 0
                m1 == 1 -> 1
                m2 == 1 -> 2
                else -> 3
            }
            var othersOk = true
            if (g != 0 && s0 > 0 && !canDecomposeSuitNoPair(counts, 0)) othersOk = false
            if (othersOk && g != 1 && s1 > 0 && !canDecomposeSuitNoPair(counts, 9)) othersOk = false
            if (othersOk && g != 2 && s2 > 0 && !canDecomposeSuitNoPair(counts, 18)) othersOk = false
            if (othersOk && g != 3 && s3 > 0 && !canDecomposeHonorsNoPair(counts)) othersOk = false
            if (othersOk) {
                mask = mask or collectGroupWaits(counts, remaining, g, needPair = true)
            }
        } else if (c1 == 0 && c2 == 2) {
            // Exactly two groups have sum % 3 == 2; the other two have sum % 3 == 0 (no pair).
            var othersOk = true
            if (m0 == 0 && s0 > 0 && !canDecomposeSuitNoPair(counts, 0)) othersOk = false
            if (othersOk && m1 == 0 && s1 > 0 && !canDecomposeSuitNoPair(counts, 9)) othersOk = false
            if (othersOk && m2 == 0 && s2 > 0 && !canDecomposeSuitNoPair(counts, 18)) othersOk = false
            if (othersOk && m3 == 0 && s3 > 0 && !canDecomposeHonorsNoPair(counts)) othersOk = false
            if (othersOk) {
                val g1 = when {
                    m0 == 2 -> 0
                    m1 == 2 -> 1
                    else -> 2
                }
                val g2 = when {
                    m3 == 2 -> 3
                    m2 == 2 -> 2
                    else -> 1
                }
                if (canDecomposeGroupWithPair(counts, g2)) {
                    mask = mask or collectGroupWaits(counts, remaining, g1, needPair = false)
                }
                if (canDecomposeGroupWithPair(counts, g1)) {
                    mask = mask or collectGroupWaits(counts, remaining, g2, needPair = false)
                }
            }
        }

        if (isClosed) {
            // Seven Pairs: 13 tiles with exactly 1 odd-count tile type (counts[t] == 1 or 3).
            // It needs the whole hand concealed with no melds at all, which is exactly
            // `setsNeeded == 4`. `isClosed` alone does not say that: a caller that treats
            // a concealed kong as closed passes fewer sets with `isClosed`.
            if (setsNeeded == 4 && sp7Odd == 1 && remaining[sp7OddTile] > 0) {
                mask = mask or (1L shl sp7OddTile)
            }
            // Thirteen Terminals: quick gate (all 13 tiles must be terminals/honors).
            val termSum = counts[0] + counts[8] + counts[9] + counts[17] + counts[18] + counts[26] + s3
            if (termSum == 13) {
                var distinct = 0
                var missing = -1
                val terms = THIRTEEN_TERMINALS
                for (t in terms) {
                    if (counts[t] > 0) {
                        distinct++
                    } else {
                        missing = t
                    }
                }
                if (distinct == 13) {
                    for (t in terms) {
                        if (remaining[t] > 0) mask = mask or (1L shl t)
                    }
                } else if (distinct == 12 && remaining[missing] > 0) {
                    mask = mask or (1L shl missing)
                }
            }
        }

        return mask
    }

    private val THIRTEEN_TERMINALS = intArrayOf(0, 8, 9, 17, 18, 26, 27, 28, 29, 30, 31, 32, 33)

    private fun canDecomposeHonorsNoPair(counts: IntArray): Boolean {
        for (i in 27 until NUM_TILE_TYPES) {
            val c = counts[i]
            if (c != 0 && c != 3) return false
        }
        return true
    }

    private fun canDecomposeHonorsWithPair(counts: IntArray): Boolean {
        var pairs = 0
        for (i in 27 until NUM_TILE_TYPES) {
            val c = counts[i]
            if (c == 0) continue
            val rem = c % 3
            if (rem == 1) return false
            if (rem == 2) {
                pairs++
                if (pairs > 1) return false
            }
        }
        return pairs == 1
    }

    private fun canDecomposeGroupWithPair(counts: IntArray, group: Int): Boolean =
        if (group == 3) canDecomposeHonorsWithPair(counts) else canDecomposeSuitWithPair(counts, group * 9)

    private fun collectGroupWaits(
        counts: IntArray,
        remaining: IntArray,
        group: Int,
        needPair: Boolean,
    ): Long {
        var mask = 0L
        if (group == 3) {
            if (needPair) {
                var singleTile = -1
                var singleCount = 0
                var pairA = -1
                var pairB = -1
                var pairCount = 0
                for (t in 27 until NUM_TILE_TYPES) {
                    val c = counts[t]
                    if (c == 0 || c == 3) continue
                    when (c) {
                        1 -> {
                            singleTile = t
                            singleCount++
                        }
                        2 -> {
                            if (pairCount == 0) pairA = t else pairB = t
                            pairCount++
                        }
                        else -> return 0L
                    }
                }
                if (singleCount == 1 && pairCount == 0) {
                    if (remaining[singleTile] > 0) mask = 1L shl singleTile
                } else if (singleCount == 0 && pairCount == 2) {
                    if (remaining[pairA] > 0) mask = mask or (1L shl pairA)
                    if (remaining[pairB] > 0) mask = mask or (1L shl pairB)
                }
                return mask
            }
            var pairTile = -1
            var pairCount = 0
            for (t in 27 until NUM_TILE_TYPES) {
                val c = counts[t]
                if (c == 0 || c == 3) continue
                if (c != 2) return 0L
                pairTile = t
                pairCount++
                if (pairCount > 1) return 0L
            }
            if (pairCount == 1 && remaining[pairTile] > 0) {
                mask = 1L shl pairTile
            }
            return mask
        }

        val base = group * 9
        for (r in 0 until 9) {
            val t = base + r
            if (remaining[t] <= 0) continue
            // Any winning tile in a regular suit decomposition must touch an existing tile in the suit.
            if (counts[t] == 0 &&
                (r == 0 || counts[t - 1] == 0) &&
                (r == 8 || counts[t + 1] == 0)
            ) {
                continue
            }
            ++counts[t]
            val ok = if (needPair) {
                canDecomposeSuitWithPair(counts, base)
            } else {
                canDecomposeSuitNoPair(counts, base)
            }
            --counts[t]
            if (ok) mask = mask or (1L shl t)
        }
        return mask
    }

    /**
     * Exact zero-allocation suit decomposition check without a pair: because 3 identical
     * chows `(r, r+1, r+2)` consume the exact same tiles as 3 pungs, taking `rem % 3`
     * chows starting at the leftmost rank `r` is always optimal.
     */
    private fun canDecomposeSuitNoPair(counts: IntArray, base: Int): Boolean {
        var sub1 = 0
        var sub2 = 0
        for (r in 0 until 9) {
            val rem = counts[base + r] - sub1
            if (rem < 0) return false
            val chows = rem % 3
            if (chows > 0 && r > 6) return false
            sub1 = sub2 + chows
            sub2 = chows
        }
        return sub1 == 0 && sub2 == 0
    }

    private fun canDecomposeSuitWithPair(counts: IntArray, base: Int): Boolean {
        for (pairR in 0 until 9) {
            if (counts[base + pairR] < 2) continue
            var sub1 = 0
            var sub2 = 0
            var ok = true
            for (r in 0 until 9) {
                val c = if (r == pairR) counts[base + r] - 2 else counts[base + r]
                val rem = c - sub1
                if (rem < 0) {
                    ok = false
                    break
                }
                val chows = rem % 3
                if (chows > 0 && r > 6) {
                    ok = false
                    break
                }
                sub1 = sub2 + chows
                sub2 = chows
            }
            if (ok && sub1 == 0 && sub2 == 0) return true
        }
        return false
    }

    fun isSevenPairsHand(counts: IntArray): Boolean {
        var pairCount = 0
        for (count in counts) {
            if (count == 0) continue
            when (count) {
                2 -> ++pairCount
                4 -> pairCount += 2
                else -> return false
            }
        }
        return pairCount == 7
    }

    /**
     * Thirteen Terminals: each of the 13 terminal/honor types has count 1 or 2,
     * exactly one pair, and no non-terminal tile at all.
     */
    fun isThirteenTerminalsHand(counts: IntArray): Boolean {
        var excessPairs = 0

        fun check(tile: Int): Boolean {
            val n = counts[tile]
            if ((n - 1).toUInt() > 1u) return false
            excessPairs += n - 1
            return true
        }

        if (!check(0)) return false // CHAR_1
        if (!check(8)) return false // CHAR_9
        if (!check(9)) return false // DOT_1
        if (!check(17)) return false // DOT_9
        if (!check(18)) return false // BAMBOO_1
        if (!check(26)) return false // BAMBOO_9
        if (!check(27)) return false // EAST
        if (!check(28)) return false // SOUTH
        if (!check(29)) return false // WEST
        if (!check(30)) return false // NORTH
        if (!check(31)) return false // RED
        if (!check(32)) return false // GREEN
        if (!check(33)) return false // WHITE

        if (excessPairs != 1) return false

        // Ensure no non-terminal tiles: the 13 indices above are already
        // validated, so only the suited ranks 2..8 of each suit are left.
        for (suit in 0 until 3) {
            val base = suit * 9
            for (rank in 1..7) {
                if (counts[base + rank] > 0) return false
            }
        }

        return true
    }

    /**
     * Official ZJ Nine Gates win: the hand must have been a 9-way call, so
     * removing [winningTile] must leave exactly `1112345678999` in one suit.
     *
     * The completed 14-tile shape alone is not enough: the same multiset can be
     * reached from a one-way wait (e.g. `1111m 345678m 999m` waiting on `2m`).
     */
    fun isNineGatesWin(counts: IntArray, suit: Int, winningTile: Int): Boolean {
        if (suit !in 0..2) return false
        val base = suit * 9
        if (winningTile !in base..base + 8 || counts[winningTile] == 0) return false
        val winRank = winningTile - base

        for (rank in 0..8) {
            val expected = if (rank == 0 || rank == 8) 3 else 1
            val actual = counts[base + rank] - if (rank == winRank) 1 else 0
            if (actual != expected) return false
        }
        // Every scorer gates this on pureOneSuit; the caller owns that invariant.
        return true
    }

    private fun isSuited(tile: Int): Boolean = tile < 27
    private fun suitPos(tile: Int): Int = tile % 9

    private fun collectDecompositions(
        counts: IntArray,
        pos: Int,
        setsNeeded: Int,
        needPair: Boolean,
        currentSets: ArrayList<ConcealedSet>,
        getPair: () -> Int,
        setPair: (Int) -> Unit,
        onSetEnter: (ConcealedSet) -> Unit,
        onSetExit: (ConcealedSet) -> Unit,
        onLeaf: () -> Unit,
        stopWhenFound: () -> Boolean = { false },
    ) {
        var p = pos
        while (p < NUM_TILE_TYPES && counts[p] == 0) ++p

        if (p == NUM_TILE_TYPES) {
            if (setsNeeded == 0 && !needPair) onLeaf()
            return
        }

        if (stopWhenFound()) return

        if (needPair && counts[p] >= 2) {
            counts[p] -= 2
            setPair(p)
            collectDecompositions(
                counts, p, setsNeeded, false, currentSets,
                getPair, setPair, onSetEnter, onSetExit, onLeaf, stopWhenFound,
            )
            setPair(-1)
            counts[p] += 2
            if (stopWhenFound()) return
        }

        if (setsNeeded > 0) {
            if (counts[p] >= 3) {
                val set = ConcealedSet(SetType.Pung, p)
                counts[p] -= 3
                currentSets.add(set)
                onSetEnter(set)
                collectDecompositions(
                    counts, p, setsNeeded - 1, needPair, currentSets,
                    getPair, setPair, onSetEnter, onSetExit, onLeaf, stopWhenFound,
                )
                onSetExit(set)
                currentSets.removeAt(currentSets.lastIndex)
                counts[p] += 3
                if (stopWhenFound()) return
            }

            if (isSuited(p) && suitPos(p) <= 6 &&
                counts[p + 1] >= 1 && counts[p + 2] >= 1
            ) {
                val set = ConcealedSet(SetType.Chow, p)
                --counts[p]
                --counts[p + 1]
                --counts[p + 2]
                currentSets.add(set)
                onSetEnter(set)
                collectDecompositions(
                    counts, p, setsNeeded - 1, needPair, currentSets,
                    getPair, setPair, onSetEnter, onSetExit, onLeaf, stopWhenFound,
                )
                onSetExit(set)
                currentSets.removeAt(currentSets.lastIndex)
                ++counts[p]
                ++counts[p + 1]
                ++counts[p + 2]
            }
        }
    }
}
