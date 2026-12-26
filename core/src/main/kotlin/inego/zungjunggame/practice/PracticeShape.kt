package inego.zungjunggame.practice

import inego.zungjunggame.engine.NUM_CHOW_TYPES
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PatternIds as P
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Tiles

// Same meld codes as the practice catalog. A pung and its promoted kong have the same shape.
internal const val CHOW = NUM_TILE_TYPES
internal fun meldBase(code: Int): Int =
    if (code < CHOW) code else (code - CHOW) / 7 * 9 + (code - CHOW) % 7

/** Necessary conditions on one decomposition. The scorer still decides which decomposition wins. */
internal class PracticeShape(private val goals: PracticeGoals, private val wind: Int) {
    private val ids = goals.patterns
    val closed = P.CONCEALED_HAND in ids || P.FOUR_CONCEALED_TRIPLETS in ids
    private val noDeclarations = P.SEVEN_PAIRS in ids || P.NINE_GATES in ids || P.THIRTEEN_TERMINALS in ids
    val oneSuit = P.PURE_ONE_SUIT in ids || P.MIXED_ONE_SUIT in ids
    private val greater = P.PURE_GREATER_TERMINALS in ids || P.MIXED_GREATER_TERMINALS in ids
    private val lesser = P.PURE_LESSER_TERMINALS in ids || P.MIXED_LESSER_TERMINALS in ids
    private val noHonors = P.PURE_ONE_SUIT in ids || P.PURE_GREATER_TERMINALS in ids || P.PURE_LESSER_TERMINALS in ids
    val kongs = when {
        P.FOUR_KONGS in ids -> 4
        P.THREE_KONGS in ids -> 3
        P.TWO_KONGS in ids -> 2
        P.ONE_KONG in ids -> 1
        else -> null
    }
    private val hidden = when {
        P.FOUR_CONCEALED_TRIPLETS in ids -> 4
        P.THREE_CONCEALED_TRIPLETS in ids -> 3
        P.TWO_CONCEALED_TRIPLETS in ids -> 2
        else -> 0
    }

    private fun allowsTile(tile: Int): Boolean =
        (!noHonors || tile < Tiles.EAST) &&
            (P.ALL_HONORS !in ids || tile >= Tiles.EAST) &&
            (P.NO_TERMINALS !in ids || Tiles.isSimple(tile)) &&
            (!greater || Tiles.isTerminalOrHonor(tile))

    private fun allowsSetTile(tile: Int) = allowsTile(tile) && (!lesser || Tiles.isTerminalOrHonor(tile))

    fun allowsPair(tile: Int): Boolean = allowsSetTile(tile) &&
        (P.SMALL_THREE_DRAGONS !in ids || tile in Tiles.RED..Tiles.WHITE) &&
        (P.SMALL_THREE_WINDS !in ids && P.SMALL_FOUR_WINDS !in ids || tile in Tiles.EAST..Tiles.NORTH) &&
        (P.SMALL_THREE_SIMILAR_TRIPLETS !in ids || tile < Tiles.EAST)

    val requiresHonor = P.MIXED_ONE_SUIT in ids || P.MIXED_LESSER_TERMINALS in ids ||
        P.MIXED_GREATER_TERMINALS in ids

    fun allowsMeld(code: Int): Boolean {
        if (code < CHOW) return P.ALL_SEQUENCES !in ids && allowsSetTile(code)
        val base = meldBase(code)
        return P.ALL_TRIPLETS !in ids && !greater && allowsTile(base) && allowsTile(base + 2) &&
            (!lesser || base % 9 == 0 || base % 9 == 6)
    }

    /** Only committed declarations constrain the suit. Concealed tiles can still be discarded. */
    fun accepts(hand: PlayerState): Boolean {
        if (noDeclarations && hand.meldCount != 0) return false
        var suit = -1
        var declaredKongs = 0
        var concealedKongs = 0
        val counts = IntArray(CHOW + NUM_CHOW_TYPES)
        for (i in 0 until hand.meldCount) {
            val code = hand.meldValue[i] + if (hand.meldKind[i] == PlayerState.MELD_CHOW) CHOW else 0
            val kind = if (code < CHOW) hand.pungsKongs[code] else PlayerState.PK_NONE
            if (kind >= PlayerState.PK_OPEN_KONG) declaredKongs++
            if (kind == PlayerState.PK_CONCEALED_KONG) concealedKongs++ else if (closed) return false
            if (!allowsMeld(code)) return false
            counts[code]++
            val tile = meldBase(code)
            if (oneSuit && tile < Tiles.EAST) {
                if (suit >= 0 && suit != tile / 9) return false
                suit = tile / 9
            }
        }
        return (kongs == null || declaredKongs <= kongs) &&
            fits(counts, 4 - hand.meldCount, concealedKongs)
    }

    // A required group must fit in the remaining slots even if every missing tile is available.
    // These tests are lower bounds only. In particular an exact tier can be superseded at scoring.
    fun fits(m: IntArray, left: Int, concealedSets: Int): Boolean {
        if (concealedSets + left < hidden) return false
        val dragons = m[Tiles.RED] + m[Tiles.GREEN] + m[Tiles.WHITE]
        if (dragons + m[wind] + left < goals.minimumValueHonors) return false
        val winds = m[Tiles.EAST] + m[Tiles.SOUTH] + m[Tiles.WEST] + m[Tiles.NORTH]
        for (id in ids) {
            val possible = when (id) {
                P.BIG_THREE_DRAGONS -> dragons + left >= 3
                P.SMALL_THREE_DRAGONS -> dragons + left >= 2
                P.BIG_FOUR_WINDS -> winds + left >= 4
                P.SMALL_FOUR_WINDS, P.BIG_THREE_WINDS -> winds + left >= 3
                P.SMALL_THREE_WINDS -> winds + left >= 2
                P.THREE_SIMILAR_SEQUENCES -> runs(m, CHOW, 7, 3, left)
                P.NINE_TILE_STRAIGHT -> (0..2).any { runs(m, CHOW + 7 * it, 3, 3, left, starts = 1) }
                P.THREE_SIMILAR_TRIPLETS -> runs(m, 0, 9, 3, left)
                P.SMALL_THREE_SIMILAR_TRIPLETS -> (0..8).any { m[it] + m[it + 9] + m[it + 18] + left >= 2 }
                P.THREE_CONSECUTIVE_TRIPLETS, P.FOUR_CONSECUTIVE_TRIPLETS -> {
                    val n = if (id == P.THREE_CONSECUTIVE_TRIPLETS) 3 else 4
                    (0..2).any { runs(m, it * 9, 1, n, left, starts = 10 - n) }
                }
                P.TWO_IDENTICAL_SEQUENCES -> (CHOW until m.size).any { m[it] + left >= 2 }
                P.THREE_IDENTICAL_SEQUENCES -> (CHOW until m.size).any { m[it] + left >= 3 }
                P.FOUR_IDENTICAL_SEQUENCES -> (CHOW until m.size).any { m[it] + left >= 4 }
                P.TWO_IDENTICAL_SEQUENCES_TWICE ->
                    (CHOW until m.size).sumOf { m[it] / 2 } + left >= 2
                else -> true
            }
            if (!possible) return false
        }
        return true
    }

    private fun runs(m: IntArray, base: Int, step: Int, size: Int, left: Int, starts: Int = step): Boolean =
        (0 until starts).any { offset ->
            (0 until size).count { m[base + offset + it * step] == 0 } <= left
        }
}
