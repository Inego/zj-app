package inego.zungjunggame.practice

import com.badlogic.gdx.utils.JsonReader
import com.badlogic.gdx.utils.JsonValue
import inego.zungjunggame.engine.HuCheck
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Assume

class ReverseGeneratorUnitTest {

    // ------------------------------------------------------------------- codec

    @Test
    fun codecRoundTrip() {
        assertEquals(23, ReverseStepCodec.FIELD_COUNT)
        assertEquals(2301, ReverseStepCodec.FIELDS.sumOf { it.second })
        assertEquals(2301, ReverseStepCodec.TOTAL_LOGITS)

        val cases: List<Triple<RevEvent, RevDraw?, RevSource?>> = listOf(
            Triple(ActRevEvent(2, "Discard", 17, "hand"), RevDraw(2, 9, "ordinary"), null),
            Triple(ActRevEvent(0, "Discard", 33, "drawn"), null, null),
            Triple(ActRevEvent(1, "Keep", 33), null, null),
            Triple(ActRevEvent(3, "Hu", 300), RevDraw(3, 5, "ordinary"), null),
            Triple(ActRevEvent(0, "ConcealedKong", 4), RevDraw(0, 20, "supplement"), null),
            Triple(ActRevEvent(1, "PromoteKong", 8), null, null),
            Triple(
                ReactRevEvent(List(4) { BidChoice("Pass", 0) }),
                RevDraw(2, 7, "ordinary"), RevSource(1, 3),
            ),
            Triple(
                ReactRevEvent(listOf(null, BidChoice("Pass", 0), BidChoice("Kong", 11), BidChoice("Pass", 0))),
                RevDraw(3, 12, "supplement"), RevSource(3, 11),
            ),
            Triple(
                ReactRevEvent(listOf(null, BidChoice("Chow", 6), BidChoice("Pass", 0), BidChoice("Pass", 0))),
                null, RevSource(0, 7),
            ),
            Triple(
                ReactRevEvent(List(4) { BidChoice("Pass", 0) }),
                null, RevSource(2, 15),
            ),
            Triple(
                ReactRevEvent(listOf(null, BidChoice("Pass", 0), BidChoice("Hu", 640), BidChoice("Pass", 0))),
                null, RevSource(0, 21),
            ),
        )
        for ((event, draw, source) in cases) {
            val row = ReverseStepCodec.eventFields(event, draw, source)
            val (decodedEvent, decodedDraw) = ReverseStepCodec.decodeStep(row)
            assertEquals(draw, decodedDraw, "draw round-trip for $event")
            assertEquals(event, decodedEvent, "event round-trip for $event")
            assertTrue(row.contentEquals(ReverseStepCodec.eventFields(decodedEvent!!, decodedDraw, source)))
        }
    }

    @Test
    fun finalizeTransitionsOriginRelabeling() {
        fun rowsOfChronological(vararg items: Triple<RevEvent, RevDraw?, RevSource?>): List<IntArray> {
            val sentinel = IntArray(ReverseStepCodec.FIELD_COUNT) { -1 }
            val chronological = items.map { ReverseStepCodec.eventFields(it.first, it.second, it.third) }
            return listOf(sentinel) + chronological.asReversed()
        }
        val reactDraw = Triple<RevEvent, RevDraw?, RevSource?>(
            ReactRevEvent(List(4) { BidChoice("Pass", 0) }),
            RevDraw(1, 5, "ordinary"), RevSource(0, 3),
        )
        // Discard of the just-drawn tile type becomes drawn even when authored hand.
        val (eventsA, drawsA) = ReverseStepCodec.finalizeTransitions(
            rowsOfChronological(reactDraw, Triple(ActRevEvent(1, "Discard", 5, "hand"), null, null)),
        )
        assertEquals("drawn", (eventsA[1] as ActRevEvent).origin)
        assertEquals(listOf(RevDraw(1, 5, "ordinary")), drawsA)
        // Keep does not reset the previous draw.
        val (eventsB, _) = ReverseStepCodec.finalizeTransitions(
            rowsOfChronological(
                reactDraw,
                Triple(ActRevEvent(1, "Keep", 9), null, null),
                Triple(ActRevEvent(1, "Discard", 5, "hand"), null, null),
            ),
        )
        assertEquals("drawn", (eventsB[2] as ActRevEvent).origin)
        assertTrue(eventsB[1] is ActRevEvent && (eventsB[1] as ActRevEvent).choiceKind == "Keep")
        // Authored drawn with no matching draw relabels to hand.
        val (eventsC, drawsC) = ReverseStepCodec.finalizeTransitions(
            rowsOfChronological(Triple(ActRevEvent(0, "Discard", 7, "drawn"), null, null)),
        )
        assertEquals("hand", (eventsC[0] as ActRevEvent).origin)
        assertTrue(drawsC.isEmpty())
        // Sentinel-only rows (opening) decode to nothing.
        val (eventsD, drawsD) = ReverseStepCodec.finalizeTransitions(
            listOf(IntArray(ReverseStepCodec.FIELD_COUNT) { -1 }),
        )
        assertTrue(eventsD.isEmpty() && drawsD.isEmpty())
    }

    @Test
    fun buildWallNormalSpillConservation() {
        val rng = Random(1234)
        fun deckHandsAndRest(dealer: Int, drawCount: Int): Triple<List<List<Int>>, List<RevDraw>, IntArray> {
            val deck = mutableListOf<Int>()
            for (t in 0..33) repeat(4) { deck += t }
            deck.shuffle(Random(99))
            val hands = mutableListOf<MutableList<Int>>()
            var cursor = 0
            for (seat in 0..3) {
                val size = 13 + (if (seat == dealer) 1 else 0)
                hands += deck.subList(cursor, cursor + size).toMutableList()
                cursor += size
            }
            val draws = (0 until drawCount).map { i ->
                RevDraw(seat = i % 4, tile = deck[cursor + i], kind = "ordinary")
            }
            val remaining = IntArray(34)
            val used = deck.subList(0, cursor + drawCount)
            for (t in 0..33) remaining[t] = 4 - used.count { it == t }
            return Triple(hands, draws, remaining)
        }

        // Normal + conservation.
        val (hands, draws, remaining) = deckHandsAndRest(dealer = 2, drawCount = 20)
        val wall = ReverseStepCodec.buildWall(hands, 2, draws, remaining, rng)
        assertEquals(136, wall.size)
        val wallCounts = IntArray(34)
        for (t in wall) wallCounts[t]++
        assertTrue(wallCounts.all { it == 4 }, "conservation failed: ${wallCounts.toList()}")

        // Quarter spill: dealer 0 fills quarter 0 (14 + 17 draws = 31); the 18th
        // draw spills to the donor quarter with most slots left (seat 1: 18 left).
        val spillHands = listOf(
            (0..13).toList(),
            (14..26).toList(),
            (27..33) + (0..5).toList(),
            (6..18).toList(),
        )
        val usedCounts = IntArray(34)
        for (hand in spillHands) for (t in hand) usedCounts[t]++
        val freeTiles = mutableListOf<Int>()
        for (t in 0..33) repeat(4 - usedCounts[t]) { freeTiles += t }
        val spillDraws = freeTiles.take(18).map { RevDraw(seat = 0, tile = it, kind = "ordinary") }
        val spillRemaining = IntArray(34)
        for (t in freeTiles.drop(18)) spillRemaining[t]++
        val spillWall = ReverseStepCodec.buildWall(spillHands, 0, spillDraws, spillRemaining, Random(7))
        assertEquals(spillDraws[17].tile, spillWall[61])
        assertEquals(136, spillWall.size)
    }

    // ---------------------------------------------------------------- verifier

    private fun fixtureDir(): File? {
        var dir: File? = File("").absoluteFile
        repeat(5) {
            val candidate = dir?.let { File(it, "zj-nn/rust/tests/fixtures/practice") }
            if (candidate != null && candidate.isDirectory) return candidate
            val nested = dir?.let { File(it, "../zj-nn/rust/tests/fixtures/practice") }
            if (nested != null && nested.isDirectory) return nested
            dir = dir?.parentFile
        }
        return null
    }

    private class Fixture(
        val deal: PracticeDeal,
        val events: List<RevEvent>,
        val draws: List<RevDraw>,
        val stepDraws: List<RevDraw?>,
        val cut: Int,
    )

    private fun loadFixture(): Fixture {
        val dir = fixtureDir()
        Assume.assumeTrue("practice fixtures not found", dir != null)
        val file = dir!!.listFiles { f -> f.name.endsWith(".trace.json") }!!
            .sortedBy { it.name }
            .firstOrNull { f ->
                val deal = JsonReader().parse(f.readText(Charsets.UTF_8))["deal"]
                deal.getString("wall_mode") == "personal"
            } ?: error("no personal fixture")
        val trace = JsonReader().parse(file.readText(Charsets.UTF_8))
        val dealJson = trace["deal"]
        val deal = PracticeDeal(
            wallMode = "personal",
            dealer = dealJson.getInt("dealer"),
            wall = dealJson["wall"].map { it.asInt() }.toIntArray(),
            allowChickenHands = dealJson.getBoolean("allow_chicken_hands"),
        )
        val events = mutableListOf<RevEvent>()
        val draws = mutableListOf<RevDraw>()
        val stepDraws = mutableListOf<RevDraw?>()
        for (step in trace["steps"]) {
            val eventJson = step["event"]
            events += if (eventJson.getString("kind") == "act") {
                ActRevEvent(
                    seat = eventJson.getInt("seat"),
                    choiceKind = eventJson["choice"].getString("kind"),
                    payload = eventJson["choice"].getInt("payload"),
                    origin = eventJson.getString("origin"),
                )
            } else {
                ReactRevEvent(eventJson["bids"].map { bid ->
                    if (bid == null || bid.isNull) null
                    else BidChoice(bid.getString("kind"), bid.getInt("payload"))
                })
            }
            val drawJson = step["draw"]
            val stepDraw = if (drawJson != null && !drawJson.isNull) {
                RevDraw(drawJson.getInt("seat"), drawJson.getInt("tile"), drawJson.getString("kind"))
            } else null
            stepDraws += stepDraw
            if (stepDraw != null) draws += stepDraw
        }
        return Fixture(deal, events, draws, stepDraws, trace.getInt("cut"))
    }

    @Test
    fun verifierAcceptsRealFixtureAndRejectsMutations() {
        val fixture = loadFixture()
        val line = PracticeLine(fixture.deal, fixture.events, start = 0, cut = fixture.cut)
        val verified = PracticeVerifier.verify(PracticeRequest(), line, fixture.draws)
        val cutState = verified.cutState
        val cutPhase = PracticeVerifier.phaseAt(cutState, fixture.cut)

        // Illegal action: wrong acting seat on the first act event.
        val firstActIndex = fixture.events.indexOfFirst { it is ActRevEvent }
        Assume.assumeTrue("fixture has an act event", firstActIndex >= 0)
        val illegalEvents = fixture.events.toMutableList()
        val firstAct = illegalEvents[firstActIndex] as ActRevEvent
        illegalEvents[firstActIndex] = firstAct.copy(seat = (firstAct.seat + 1) % 4)
        assertFailsWith<ReverseRejectedException> {
            PracticeVerifier.verify(PracticeRequest(), line.copy(events = illegalEvents), fixture.draws)
        }

        // Draw mismatch.
        Assume.assumeTrue("fixture has a draw", fixture.draws.isNotEmpty())
        val wrongDraws = fixture.draws.mapIndexed { i, draw ->
            if (i == 0) draw.copy(tile = (draw.tile + 1) % 34) else draw
        }
        assertFailsWith<ReverseRejectedException> {
            PracticeVerifier.verify(PracticeRequest(), line, wrongDraws)
        }

        // Wrong discard origin: author "drawn" where the previous step's draw
        // tile/seat differ (engine pre-check must reject).
        val originTarget = fixture.events.withIndex().firstOrNull { (i, event) ->
            i >= 1 && event is ActRevEvent && event.choiceKind == "Discard" &&
                fixture.stepDraws[i - 1].let { prev ->
                    prev == null || prev.tile != event.payload || prev.seat != event.seat
                }
        }?.index
        Assume.assumeTrue("fixture has a discard to mutate", originTarget != null)
        val originEvents = fixture.events.toMutableList()
        val target = originEvents[originTarget!!] as ActRevEvent
        originEvents[originTarget] = target.copy(origin = "drawn")
        assertFailsWith<ReverseRejectedException> {
            PracticeVerifier.verify(PracticeRequest(), line.copy(events = originEvents), fixture.draws)
        }

        // Wrong phase / live / concealed / history target fields.
        val otherPhase = listOf(
            "opening", "after_draw", "after_discard", "after_claim",
            "after_supplement", "terminal", "robbing_kong", "act_on_hand",
        ).first { it != cutPhase }
        assertFailsWith<ReverseRejectedException> {
            PracticeVerifier.verify(PracticeRequest(target = PracticeTarget(phase = otherPhase)), line, fixture.draws)
        }
        assertFailsWith<ReverseRejectedException> {
            PracticeVerifier.verify(
                PracticeRequest(target = PracticeTarget(liveRemaining = LiveRemaining(exact = cutState.liveWallSize + 1))),
                line, fixture.draws,
            )
        }
        val wrongConcealed = mutableListOf<Int>()
        for (t in 0..33) repeat(cutState.players[0].concealed[t]) { wrongConcealed += t }
        if (wrongConcealed.isNotEmpty()) {
            wrongConcealed[0] = (wrongConcealed[0] + 1) % 34
            assertFailsWith<ReverseRejectedException> {
                PracticeVerifier.verify(
                    PracticeRequest(target = PracticeTarget(seats = mapOf(0 to SeatObservation(concealed = wrongConcealed)))),
                    line, fixture.draws,
                )
            }
        }
        val discardPairs = fixture.events.filterIsInstance<ActRevEvent>()
            .filter { it.choiceKind == "Discard" }.map { it.seat to it.payload }.toSet()
        val bogusTile = (0..33).first { (0 to it) !in discardPairs }
        assertFailsWith<ReverseRejectedException> {
            PracticeVerifier.verify(
                PracticeRequest(target = PracticeTarget(history = listOf(HistoryEvent(0, bogusTile)))),
                line, fixture.draws,
            )
        }
        // Wrong melds: only when the cut state actually has melds.
        val meldSeat = (0..3).firstOrNull { PracticeVerifier.actualMelds(cutState, it).isNotEmpty() }
        if (meldSeat != null) {
            val actual = PracticeVerifier.actualMelds(cutState, meldSeat)
            val mutated = actual.mapIndexed { i, meld ->
                if (i == 0) meld.copy(tiles = meld.tiles.mapIndexed { j, t -> if (j == 0) (t + 1) % 34 else t }.toMutableList())
                else meld
            }
            val requestMelds = mutated.map {
                RequestMeld(it.kind, it.tiles, it.claimed, it.from, it.order)
            }
            assertFailsWith<ReverseRejectedException> {
                PracticeVerifier.verify(
                    PracticeRequest(target = PracticeTarget(seats = mapOf(meldSeat to SeatObservation(melds = requestMelds)))),
                    line, fixture.draws,
                )
            }
        }
    }

    // ------------------------------------------------------------ winning waits

    @Test
    fun winningWaitsMatchHuCheck() {
        val rng = Random(20261221)
        fun check(counts: IntArray, openMelds: Int, label: String) {
            val remaining = IntArray(34) { 4 - counts[it] }
            val expected = winningWaits(counts.copyOf(), remaining.copyOf(), openMelds)
            val mask = HuCheck.winningWaitMask(counts.copyOf(), remaining.copyOf(), 4 - openMelds, openMelds == 0)
            val actual = (0..33).filter { (mask shr it) and 1L == 1L }.toSet()
            assertEquals(expected, actual, "$label openMelds=$openMelds counts=${counts.toList()}")
        }
        repeat(400) { trial ->
            val openMelds = rng.nextInt(0, 5)
            val total = (4 - openMelds) * 3 + 1
            val deck = mutableListOf<Int>()
            for (t in 0..33) repeat(4) { deck += t }
            deck.shuffle(rng)
            val counts = IntArray(34)
            for (tile in deck.take(total)) counts[tile]++
            check(counts, openMelds, "random$trial")
        }
        // Seven pairs one-wait.
        val sevenPairs = IntArray(34).also { c ->
            for (t in 0..5) { c[t] = 2 }
            c[6] = 1
        }
        check(sevenPairs, 0, "seven-pairs")
        // Thirteen terminals: all distinct (13-way) and 12-distinct + pair.
        val terminals = intArrayOf(0, 8, 9, 17, 18, 26, 27, 28, 29, 30, 31, 32, 33)
        val kokushi13 = IntArray(34).also { c -> for (t in terminals) c[t] = 1 }
        check(kokushi13, 0, "kokushi-13way")
        val kokushiPair = IntArray(34).also { c ->
            for (t in terminals) c[t] = 1
            c[33] = 0
            c[0] = 2
        }
        check(kokushiPair, 0, "kokushi-pair")
        // Open-melds edge: two melds, closed part needing two sets + pair.
        val openEdge = IntArray(34).also { c ->
            c[0] = 1; c[1] = 1; c[2] = 1; c[9] = 2; c[18] = 2
        }
        check(openEdge, 2, "open-edge")
    }
}
