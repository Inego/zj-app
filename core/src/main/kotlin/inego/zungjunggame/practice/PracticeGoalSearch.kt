package inego.zungjunggame.practice

import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.NUM_CHOW_TYPES
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PatternIds as P
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.ReactionContext
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engine.SeatWinds
import inego.zungjunggame.engine.Tiles

internal enum class Feasibility { Pending, Possible, Impossible }

/** Snapshot just the public possibilities at the boundary between the live game and search. */
internal class PracticeGoalSearch(state: GameState, goals: PracticeGoals, seat: Int) {
    private val branches = mutableListOf<Completions>()
    private var result = Feasibility.Pending

    init {
        val reaction = ReactionContext.fromState(state)
        if (reaction == null && state.currentPlayer == seat && state.canDeclareSelfDrawHu(seat)) {
            // The winning tile may already be in hand, including on the final draw.
            if (PracticeGoalGuard.huSatisfiesGoals(state, goals, seat)) result = Feasibility.Possible
            else if (state.liveWallSize == 0) result = Feasibility.Impossible
        }
        if (result == Feasibility.Pending) {
            val supply = state.unknownTileCountsByPlayer[seat].copyOf()
            fun branch(hand: PlayerState) {
                branches += Completions(hand, supply, state.liveWallSize, goals, seat, state.eastSeat)
            }
            // The pending discard has already left the unseen pool. Include both losing
            // the bid and every still-available way of receiving it, without peeking.
            branch(state.players[seat].copy())
            if (reaction != null && reaction.sourceSeat != seat) {
                val options = if (state.hasPendingReaction[seat]) listOf(state.pendingReactions[seat])
                    else state.enumerateReactions(reaction, seat).asList()
                for (bid in options) {
                    if (bid.kind == ChoiceKind.Hu && PracticeGoalGuard.huSatisfiesGoals(state, goals, seat))
                        result = Feasibility.Possible
                    PracticeGoalGuard.declaredHand(state, seat, bid)?.let { branch(it) }
                }
            }
            // The riverbed can only be won now. No later discard or claim can follow.
            if (reaction != null && state.liveWallSize == 0 && result == Feasibility.Pending)
                result = Feasibility.Impossible
        }
    }

    fun advance(): Feasibility {
        while (result == Feasibility.Pending && branches.isNotEmpty()) {
            when (branches.first().advance()) {
                Feasibility.Pending -> return Feasibility.Pending
                Feasibility.Possible -> result = Feasibility.Possible
                Feasibility.Impossible -> branches.removeAt(0)
            }
        }
        return if (result == Feasibility.Pending) Feasibility.Impossible else result
    }
}

/**
 * Searches the public supply, never the wall order or opponents' hands. Allow the player
 * every remaining draw, a discard per future open meld and a winning discard. This is a
 * relaxation of turn order: exhaustion proves impossibility, a witness need not be playable.
 *
 * Enumerate the scorer's eventual decomposition, including its actual open/closed choices.
 * Every legal finish has such a decomposition. Sorted melds and pairs remove permutations.
 * A suspended search owns only its own arrays and can be dropped when the position changes.
 */
private class Completions(
    private val hand: PlayerState,
    private val unseen: IntArray,
    private val wall: Int,
    private val goals: PracticeGoals,
    private val seat: Int,
    private val east: Int,
) {
    private val shape = PracticeShape(goals, SeatWinds.tileForPlayer(seat, east))
    private val held = hand.concealed.copyOf()
    private val demand = IntArray(NUM_TILE_TYPES)
    private val claims = IntArray(NUM_TILE_TYPES)
    private val melds = IntArray(NUM_TILE_TYPES + NUM_CHOW_TYPES)
    private val promotions = hand.pungsKongs.indices.filter { hand.pungsKongs[it] == PlayerState.PK_OPEN_PUNG }
    private val fixedKongs = hand.pungsKongs.count { it >= PlayerState.PK_OPEN_KONG }
    private var draws = 0
    private var work = 0
    private val search = sequence {
        yield(if (solve()) Feasibility.Possible else Feasibility.Impossible)
    }.iterator()

    fun advance(): Feasibility = search.next()

    // Yield even in branches that never reach scoring. No cutoff returns Impossible.
    private suspend fun SequenceScope<Feasibility>.checkpoint(cost: Int = 1) {
        work += cost
        if (work >= 256) {
            work = 0
            yield(Feasibility.Pending)
        }
    }

    private suspend fun SequenceScope<Feasibility>.solve(): Boolean {
        if (!shape.accepts(hand)) return false
        hand.concealed.fill(0)
        for (i in hand.openChows.indices) melds[CHOW + i] = hand.openChows[i]
        for (t in hand.pungsKongs.indices) if (hand.pungsKongs[t] != PlayerState.PK_NONE) melds[t] = 1

        val ids = goals.patterns
        if (P.THIRTEEN_TERMINALS in ids) {
            val orphans = held.indices.filter(Tiles::isTerminalOrHonor)
            for (t in orphans) if (!take(t, 1)) return false
            for (t in orphans) if (take(t, 1)) {
                if (winning()) return true
                release(t, 1)
            }
            return false
        }
        if (P.NINE_GATES in ids) {
            for (base in 0..18 step 9) {
                val ranks = base..base + 8
                for (t in ranks) {
                    val n = if (t == base || t == base + 8) 3 else 1
                    if (!take(t, n)) break
                }
                if (hand.concealed.sum() == 13) {
                    for (t in ranks) if (take(t, 1)) {
                        if (winning()) return true
                        release(t, 1)
                    }
                }
                for (t in ranks) release(t, demand[t])
            }
            return false
        }

        val tiles = held.indices.filter { shape.allowsPair(it) && held[it] + unseen[it] >= 2 }
            .sortedByDescending { held[it] }
        // Optimistic multiplicities even before melds compete for copies. This catches
        // e.g. a dead rank in every straight or too few distinct value honors at the root.
        val stock = IntArray(NUM_TILE_TYPES) { held[it] + unseen[it] }
        val capacity = IntArray(melds.size) { code ->
            val t = meldBase(code)
            if (code < CHOW) stock[t] / 3 else minOf(stock[t], stock[t + 1], stock[t + 2])
        }
        val codes = melds.indices.filter { capacity[it] > 0 && shape.allowsMeld(it) }.sortedBy { code ->
            val t = meldBase(code)
            if (code < CHOW) (3 - held[t]).coerceAtLeast(0) else (t..t + 2).count { held[it] == 0 }
        }
        // Seven Pairs can also be the only way to score a suit or terminal goal.
        val pairs = hand.meldCount == 0 && ids.all { it in pairPatterns }
        for (suit in if (shape.oneSuit) 0..2 else -1..-1) {
            fun allowed(t: Int) = suit < 0 || t >= Tiles.EAST || t / 9 == suit
            if (melds.indices.any { melds[it] > 0 && !allowed(meldBase(it)) }) continue
            val eyes = tiles.filter { allowed(it) }
            if (eyes.isEmpty()) continue
            if (shape.requiresHonor && (Tiles.EAST..Tiles.WHITE).none { melds[it] > 0 || stock[it] >= 2 }) continue
            if (P.SEVEN_PAIRS !in ids) {
                val candidates = codes.filter { allowed(meldBase(it)) }
                val upper = melds.copyOf()
                for (code in candidates) upper[code] += capacity[code]
                val extraKongs = promotions.count { stock[it] > 0 } +
                    candidates.count { it < CHOW && stock[it] == 4 }
                if (fixedKongs + minOf(wall, extraKongs) >= (shape.kongs ?: 0) &&
                    shape.fits(upper, 0, 4) && promote(0, fixedKongs, candidates, eyes)) return true
            }
            if (pairs && sevenPairs(eyes, 0, 7)) return true
        }
        return false
    }

    // Only tiles not already held or reserved as incoming claims need a wall draw.
    // The last missing tile can still arrive by Hu on a discard.
    private fun change(t: Int, n: Int, claim: Int) {
        val before = demand[t] - held[t] - claims[t]
        demand[t] += n
        claims[t] += claim
        draws += (before + n - claim).coerceAtLeast(0) - before.coerceAtLeast(0)
    }

    private fun take(t: Int, n: Int, open: Boolean = false, claimed: Boolean = false): Boolean {
        if (demand[t] + n > held[t] + unseen[t] || claimed && claims[t] >= unseen[t]) return false
        change(t, n, if (claimed) 1 else 0)
        if (draws > wall + 1) {
            change(t, -n, if (claimed) -1 else 0)
            return false
        }
        if (!open) hand.concealed[t] += n
        return true
    }

    private fun release(t: Int, n: Int, open: Boolean = false, claimed: Boolean = false) {
        if (!open) hand.concealed[t] -= n
        change(t, -n, if (claimed) -1 else 0)
    }

    private suspend fun SequenceScope<Feasibility>.sevenPairs(tiles: List<Int>, first: Int, left: Int): Boolean {
        if (left == 0) return winning()
        for (i in first until tiles.size) {
            checkpoint()
            val t = tiles[i]
            if (!take(t, 2)) continue
            // Four copies can supply two pairs.
            if (sevenPairs(tiles, i, left - 1)) return true
            release(t, 2)
        }
        return false
    }

    private suspend fun SequenceScope<Feasibility>.promote(
        i: Int, kongs: Int, codes: List<Int>, eyes: List<Int>,
    ): Boolean {
        if (i == promotions.size) {
            val hidden = hand.pungsKongs.count { it == PlayerState.PK_CONCEALED_KONG }
            return regular(codes, eyes, 0, 4 - hand.meldCount, kongs, hidden)
        }
        if (promote(i + 1, kongs, codes, eyes)) return true
        val t = promotions[i]
        if (canAddKong(kongs) && take(t, 1, open = true)) {
            hand.promoteMeldToKong(t)
            if (promote(i + 1, kongs + 1, codes, eyes)) return true
            hand.pungsKongs[t] = PlayerState.PK_OPEN_PUNG
            release(t, 1, open = true)
        }
        return false
    }

    private fun canAddKong(kongs: Int) = kongs - fixedKongs < wall && kongs < (shape.kongs ?: 4)

    private suspend fun SequenceScope<Feasibility>.regular(
        codes: List<Int>, eyes: List<Int>, first: Int, left: Int, kongs: Int, hidden: Int,
    ): Boolean {
        if (kongs + left < (shape.kongs ?: 0) || !shape.fits(melds, left, hidden)) return false
        if (left == 0) {
            val honorPair = shape.requiresHonor && (Tiles.EAST..Tiles.WHITE).none { melds[it] > 0 }
            for (t in eyes) {
                checkpoint()
                if (honorPair && t < Tiles.EAST) continue
                if (!take(t, 2)) continue
                if (winning()) return true
                release(t, 2)
            }
            return false
        }
        val mayOpen = !shape.closed && wall > 0
        for (i in first until codes.size) {
            checkpoint()
            val code = codes[i]
            val t = meldBase(code)
            melds[code]++
            if (code >= CHOW) {
                // -1 = concealed. A future claimed chow can take any of its three tiles.
                for (claim in -1..(if (mayOpen) 2 else -1)) {
                    val open = claim >= 0
                    var n = 0
                    while (n < 3 && take(t + n, 1, open, n == claim)) n++
                    if (n == 3) {
                        if (open) hand.openChows[code - CHOW]++
                        if (regular(codes, eyes, i, left - 1, kongs, hidden)) return true
                        if (open) hand.openChows[code - CHOW]--
                    }
                    for (j in 0 until n) release(t + j, 1, open, j == claim)
                }
            } else if (hand.pungsKongs[t] == PlayerState.PK_NONE) {
                for (kind in PlayerState.PK_NONE..PlayerState.PK_CONCEALED_KONG) {
                    val exposed = kind == PlayerState.PK_OPEN_PUNG || kind == PlayerState.PK_OPEN_KONG
                    val kong = kind >= PlayerState.PK_OPEN_KONG
                    if (exposed && !mayOpen || kong && !canAddKong(kongs)) continue
                    val n = if (kong) 4 else 3
                    val declared = kind != PlayerState.PK_NONE
                    if (!take(t, n, declared, exposed)) continue
                    hand.pungsKongs[t] = kind
                    if (regular(codes, eyes, i + 1, left - 1, kongs + (if (kong) 1 else 0),
                            hidden + (if (exposed) 0 else 1))) return true
                    hand.pungsKongs[t] = PlayerState.PK_NONE
                    release(t, n, declared, exposed)
                }
            }
            melds[code]--
        }
        return false
    }

    /** Try actual winning tiles: Nine Gates depends on the wait and a discard can change
     * the concealed-triplet tier, including that of a competing decomposition. */
    private suspend fun SequenceScope<Feasibility>.winning(): Boolean {
        var ordinaryChecked = false
        for (t in hand.concealed.indices) {
            if (hand.concealed[t] == 0 || unseen[t] <= claims[t]) continue
            val incoming = draws + if (demand[t] > held[t] + claims[t]) 0 else 1
            if (incoming > wall + 1) continue
            // Only a discard completing exactly three copies can change the concealed
            // triplet count. All other finishes share one score except Nine Gates.
            val triplet = hand.concealed[t] == 3
            if (triplet) {
                checkpoint(12)
                if (goals.satisfiedBy(Scoring.computeHandScoreDetails(hand, seat, east, claimedDiscard = t)))
                    return true
                if (incoming > wall) continue
            }
            if (ordinaryChecked) continue
            checkpoint(12)
            val score = Scoring.computeHandScoreDetails(hand, seat, east, winningTile = t)
            if (goals.satisfiedBy(score)) return true
            if (P.NINE_GATES !in goals.patterns && score.components.none { it.id == P.NINE_GATES })
                ordinaryChecked = true
        }
        return false
    }

    private companion object {
        val pairPatterns = setOf(P.SEVEN_PAIRS, P.NO_TERMINALS, P.ALL_HONORS, P.PURE_ONE_SUIT,
            P.MIXED_ONE_SUIT, P.MIXED_GREATER_TERMINALS, P.PURE_GREATER_TERMINALS)
    }
}
