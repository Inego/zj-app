package inego.zungjunggame.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HuCheckTest {
    private val TERMINALS_AND_HONORS =
        intArrayOf(0, 8, 9, 17, 18, 26, 27, 28, 29, 30, 31, 32, 33)

    @Test
    fun canDecomposeThreePungsAndPair() {
        // 111222333m 99s
        val counts = IntArray(NUM_TILE_TYPES)
        counts[0] = 3
        counts[1] = 3
        counts[2] = 3
        counts[26] = 2
        assertTrue(HuCheck.canDecompose(counts, setsNeeded = 3))
    }

    @Test
    fun sevenPairsAcceptsQuadAsTwoPairs() {
        val counts = IntArray(NUM_TILE_TYPES)
        counts[0] = 4 // two pairs
        counts[1] = 2
        counts[2] = 2
        counts[3] = 2
        counts[4] = 2
        counts[5] = 2
        assertTrue(HuCheck.isSevenPairsHand(counts))
    }

    @Test
    fun incompleteIsNotSevenPairs() {
        val counts = IntArray(NUM_TILE_TYPES)
        counts[0] = 2
        counts[1] = 2
        assertFalse(HuCheck.isSevenPairsHand(counts))
    }

    /**
     * ZJR-010: Seven Pairs is a fully concealed 14-tile hand with no melds at
     * all, so a hand that still needs fewer than four concealed sets can never
     * become Seven Pairs by drawing one tile. [HuCheck.winningWaitMask] used to
     * trust [isClosed] alone.
     */
    @Test
    fun sevenPairsWaitNeedsFourConcealedSets() {
        // 7 tiles = three pairs and a single: a hand that needs two concealed sets.
        // Drawing the single makes four pairs, which is not Seven Pairs.
        val counts = hand(0 to 2, 8 to 2, 9 to 2, 27 to 1)
        val remaining = IntArray(NUM_TILE_TYPES) { 4 }

        assertEquals(0L, HuCheck.winningWaitMask(counts, remaining, setsNeeded = 2, isClosed = true))
    }

    @Test
    fun waitMaskMatchesItsDefinitionForPartiallyOpenHands() {
        val remaining = IntArray(NUM_TILE_TYPES) { 4 }
        // Every hand holds `setsNeeded * 3 + 1` tiles.
        val cases = listOf(
            2 to hand(0 to 2, 8 to 2, 9 to 2, 27 to 1),
            2 to hand(0 to 3, 8 to 2, 9 to 2),
            2 to hand(0 to 2, 1 to 2, 2 to 2, 3 to 1),
            1 to hand(0 to 1, 8 to 1, 9 to 1, 27 to 1),
            0 to hand(27 to 1),
        )

        for ((setsNeeded, counts) in cases) {
            assertEquals(
                bruteForceWaits(counts, remaining, setsNeeded, isClosed = true),
                HuCheck.winningWaitMask(counts, remaining, setsNeeded, isClosed = true),
                "setsNeeded = $setsNeeded, counts = ${counts.contentToString()}",
            )
        }
    }

    @Test
    fun sevenPairsWaitIsStillReportedForAFullyConcealedHand() {
        val remaining = IntArray(NUM_TILE_TYPES) { 4 }

        // 13 tiles: six pairs and a single.
        val pairsAndSingle = hand(0 to 2, 8 to 2, 9 to 2, 17 to 2, 18 to 2, 26 to 2, 27 to 1)
        assertTrue(HuCheck.winningWaitMask(pairsAndSingle, remaining, 4, true) and (1L shl 27) != 0L)

        // 13 tiles: three quads and a single (a quad counts as two pairs).
        val quadsAndSingle = hand(0 to 4, 8 to 4, 9 to 4, 27 to 1)
        assertTrue(HuCheck.winningWaitMask(quadsAndSingle, remaining, 4, true) and (1L shl 27) != 0L)
    }

    /**
     * ZJR-012: [HuCheck.isThirteenTerminalsHand] used to validate only the 13
     * terminal/honor indices, so a hand that also carried a stray non-terminal
     * tile was still accepted. Rust's `is_thirteen_terminals_hand` rejects any
     * non-terminal tile with a non-zero count.
     */
    @Test
    fun thirteenTerminalsRejectsEveryStrayNonTerminalTile() {
        for (stray in 0 until NUM_TILE_TYPES) {
            if (stray in TERMINALS_AND_HONORS) continue
            val counts = IntArray(NUM_TILE_TYPES)
            for (t in TERMINALS_AND_HONORS) counts[t] = 1
            counts[0] = 2 // the single pair
            counts[stray] = 1

            assertFalse(
                HuCheck.isThirteenTerminalsHand(counts),
                "stray non-terminal tile $stray must not be accepted",
            )
        }
    }

    @Test
    fun thirteenTerminalsAcceptsTheThirteenTypesPlusOnePair() {
        val counts = IntArray(NUM_TILE_TYPES)
        for (t in TERMINALS_AND_HONORS) counts[t] = 1
        counts[0] = 2 // the single pair

        assertTrue(HuCheck.isThirteenTerminalsHand(counts))
    }

    private fun hand(vararg tiles: Pair<Int, Int>): IntArray {
        val counts = IntArray(NUM_TILE_TYPES)
        for ((tile, count) in tiles) counts[tile] = count
        return counts
    }

    /** The documented definition of [HuCheck.winningWaitMask], one candidate tile at a time. */
    private fun bruteForceWaits(
        counts: IntArray,
        remaining: IntArray,
        setsNeeded: Int,
        isClosed: Boolean,
    ): Long {
        var mask = 0L
        val hand = counts.copyOf()
        for (y in 0 until NUM_TILE_TYPES) {
            if (remaining[y] == 0) continue
            ++hand[y]
            val win = HuCheck.canDecompose(hand, setsNeeded) ||
                (
                    isClosed &&
                        (HuCheck.isSevenPairsHand(hand) || HuCheck.isThirteenTerminalsHand(hand))
                    )
            if (win) mask = mask or (1L shl y)
            --hand[y]
        }
        return mask
    }
}
