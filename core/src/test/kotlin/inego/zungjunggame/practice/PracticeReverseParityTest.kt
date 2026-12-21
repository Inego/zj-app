package inego.zungjunggame.practice

import com.badlogic.gdx.utils.JsonReader
import com.badlogic.gdx.utils.JsonValue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Assume

/**
 * Task 2.2 golden parity: exact-port checks of [ReverseRequestEncoder],
 * [ReverseState] (+ features) and [SamplerState] against Python goldens
 * (zj-server `training/gen_kotlin_golden.py`). Skipped cleanly unless the
 * `zj.reverseGolden` system property points at kotlin-golden.json
 * (Gradle: `-PreverseGolden=<path>`).
 */
class PracticeReverseParityTest {

    private val mismatches = mutableListOf<String>()

    private fun mismatch(caseId: String, what: String, detail: String) {
        mismatches += "$caseId $what: $detail"
    }

    @Test
    fun reverseGoldenParity() {
        val path = System.getProperty("zj.reverseGolden")
        Assume.assumeTrue("zj.reverseGolden not provided", !path.isNullOrEmpty())
        Assume.assumeTrue("golden fixture missing: $path", File(path).exists())

        val root = JsonReader().parse(File(path).readText(Charsets.UTF_8))
        for (case in root.get("cases")) {
            val caseId = case.getString("id")
            val request = requestFromJson(case.get("request"))
            checkEncode(caseId, case, request)
            checkReverseState(caseId, case)
            checkCompletion(caseId, case, request)
        }
        assertTrue(
            mismatches.isEmpty(),
            "${mismatches.size} mismatches (first 20):\n" + mismatches.take(20).joinToString("\n"),
        )
    }

    // ------------------------------------------------------------------ encode

    private fun checkEncode(caseId: String, case: JsonValue, request: PracticeRequest) {
        val goldenRowValues = case.get("encoded")
        val actual = ReverseRequestEncoder.encodeRequest(request)
        if (actual.size != goldenRowValues.size) {
            mismatch(caseId, "encodeRequest rows", "${actual.size} != ${goldenRowValues.size}")
            return
        }
        for ((r, goldenRow) in goldenRowValues.withIndex()) {
            val expected = goldenRow.map { it.asInt() }
            if (!actual[r].contentEquals(expected.toIntArray())) {
                mismatch(caseId, "encodeRequest row $r", "${actual[r].toList()} != $expected")
            }
        }
    }

    // ------------------------------------------------------------- reverse state

    private fun checkReverseState(caseId: String, case: JsonValue) {
        val boundary = boundaryFromJson(case.get("boundary"))
        case.get("boundary_raw")?.let { raw ->
            if (!raw.isNull) checkBoundaryRaw(caseId, raw, boundary)
        }
        val state = ReverseState(boundary)
        val snapshots = case.get("snapshots")
        checkSnapshot(caseId, 0, snapshots.get(0), state)
        for ((i, stepJson) in case.get("visible_steps").withIndex()) {
            state.undoStep(visibleStepFromJson(stepJson))
            checkSnapshot(caseId, i + 1, snapshots.get(i + 1), state)
        }
        if (snapshots.size != case.get("visible_steps").size + 1) {
            mismatch(caseId, "snapshot count", "${snapshots.size}")
        }
    }

    private fun checkBoundaryRaw(caseId: String, raw: JsonValue, boundary: ReverseBoundary) {
        for ((seat, rawSeat) in raw.get("seats").withIndex()) {
            val concealed = tilesFromJson(rawSeat.get("concealed")?.get("exact"))
            if (concealed != boundary.seats[seat].concealed) {
                mismatch(caseId, "raw boundary seat$seat concealed", "$concealed != ${boundary.seats[seat].concealed}")
            }
            val rawMelds = rawSeat.get("melds")?.get("exact")
            val expectedMelds = boundary.seats[seat].melds
            if (rawMelds != null && !rawMelds.isNull) {
                if (rawMelds.size != expectedMelds.size) {
                    mismatch(caseId, "raw boundary seat$seat meld count", "${rawMelds.size} != ${expectedMelds.size}")
                }
                for ((mi, rawMeld) in rawMelds.withIndex()) {
                    val tiles = tilesFromJson(rawMeld.get("tiles"))
                    val claimed = claimedFromJson(rawMeld.get("claimed"))
                    if (tiles != expectedMelds[mi].tiles || claimed != expectedMelds[mi].claimed ||
                        rawMeld.getString("kind") != expectedMelds[mi].kind
                    ) {
                        mismatch(
                            caseId, "raw boundary seat$seat meld$mi",
                            "tiles=$tiles claimed=$claimed kind=${rawMeld.getString("kind")} vs ${expectedMelds[mi]}",
                        )
                    }
                }
            }
        }
    }

    private fun checkSnapshot(caseId: String, at: Int, golden: JsonValue, state: ReverseState) {
        fun eq(what: String, actual: Any?, expected: Any?) {
            if (actual != expected) mismatch(caseId, "snapshot$at $what", "$actual != $expected")
        }
        eq("concealed", intMatrix(state.concealed), golden.get("concealed").let { intMatrixFromJson(it) })
        eq("meld_tiles", intMatrix(state.meldTiles), golden.get("meld_tiles").let { intMatrixFromJson(it) })
        eq("undone_draws", state.undoneDraws.toList(), golden.get("undone_draws").let { intList(it) })
        eq(
            "undone_discards", intMatrix(state.undoneDiscards),
            golden.get("undone_discards").let { intMatrixFromJson(it) },
        )
        eq("available_pool", state.availablePool.toList(), golden.get("available_pool").let { intList(it) })
        eq("live_remaining", state.liveRemaining, golden.getInt("live_remaining"))
        eq("boundary_kind", state.boundaryKind, golden.getString("boundary_kind"))
        eq("turn_seat", state.turnSeat, golden.getInt("turn_seat"))
        eq("acting_seat", state.actingSeat, golden.getInt("acting_seat"))
        val goldenPending = golden.get("pending")
        val expectedPending: Pair<Int, Int>? =
            if (goldenPending == null || goldenPending.isNull) null
            else goldenPending.get(0).asInt() to goldenPending.get(1).asInt()
        eq("pending", state.pending, expectedPending)
        // melds per seat
        val goldenMelds = golden.get("melds")
        for (seat in 0..3) {
            val expected = goldenMelds.get(seat)
            val actualMelds = state.melds[seat]
            if (actualMelds.size != expected.size) {
                mismatch(caseId, "snapshot$at melds seat$seat count", "${actualMelds.size} != ${expected.size}")
                continue
            }
            for ((mi, gm) in expected.withIndex()) {
                val am = actualMelds[mi]
                if (am.kind != gm.getString("kind") || am.tiles != intList(gm.get("tiles")) ||
                    am.claimed != nullableInt(gm.get("claimed")) ||
                    am.from != nullableInt(gm.get("from")) ||
                    am.order != nullableInt(gm.get("order"))
                ) {
                    mismatch(caseId, "snapshot$at melds seat$seat meld$mi", "$am != $gm")
                }
            }
        }
        // features
        val features = state.toFeatures()
        val goldenFeats = golden.get("feats")
        var featMismatch = 0
        for (tile in 0..33) {
            val row = goldenFeats.get(tile)
            for (ch in 0..15) {
                if (features.feats[tile * 16 + ch] != row.get(ch).asInt().toFloat()) featMismatch++
            }
        }
        if (featMismatch > 0) mismatch(caseId, "snapshot$at feats", "$featMismatch cells differ")
        val goldenMeta = golden.get("meta")
        if (!features.meta.contentEquals(intArrayOf(goldenMeta.get(0).asInt(), goldenMeta.get(1).asInt(), goldenMeta.get(2).asInt()))) {
            mismatch(caseId, "snapshot$at meta", "${features.meta.toList()} != ${intList(goldenMeta)}")
        }
        if (features.live != golden.getDouble("live").toFloat()) {
            mismatch(caseId, "snapshot$at live", "${features.live} != ${golden.getDouble("live")}")
        }
    }

    // --------------------------------------------------------------- completion

    private fun checkCompletion(caseId: String, case: JsonValue, request: PracticeRequest) {
        val completion = case.get("completion") ?: return
        if (completion.isNull) return
        val state = SamplerState(RequestView(request))
        for ((i, step) in completion.get("steps").withIndex()) {
            val kind = step.getString("kind")
            val value = step.getInt("value")
            // Step 0 is the forced BOS (sample_completion appends it before any
            // next_kind query); every later step must match the state machine.
            val predicted = state.nextKind()
            if (kind != "bos" && predicted != kind) {
                mismatch(caseId, "completion step$i nextKind", "$predicted != $kind")
            }
            if (COMPLETION_KIND_ORDER.indexOf(kind) != step.getInt("kind_id")) {
                mismatch(caseId, "completion step$i kind_id", kind)
            }
            val legal = state.allowed(kind)
            val goldenLegal = step.get("legal_mask")
            if (legal.size != goldenLegal.size || goldenLegal.withIndex().any { (j, v) -> legal[j] != v.asBoolean() }) {
                mismatch(caseId, "completion step$i legal_mask($kind)", "${legal.toList()} != ${goldenLegal.map { it.asBoolean() }}")
            }
            state.advance(kind, value)
            val nextKind = state.nextKind()
            if (nextKind != step.getString("next_kind")) {
                mismatch(caseId, "completion step$i got next_kind", "$nextKind != ${step.getString("next_kind")}")
            }
            val feat = state.stepFeat(nextKind)
            val goldenFeat = step.get("feat")
            var maxDelta = 0.0
            for (j in 0..35) {
                val delta = kotlin.math.abs(feat[j].toDouble() - goldenFeat.get(j).asDouble())
                if (delta > maxDelta) maxDelta = delta
            }
            if (maxDelta >= 1e-6) mismatch(caseId, "completion step$i feat", "maxDelta=$maxDelta")
        }
        checkPosition(caseId, completion.get("position"), state.toPosition())
    }

    private fun checkPosition(caseId: String, golden: JsonValue, actual: CompletionPosition) {
        fun eq(what: String, a: Any?, e: Any?) {
            if (a != e) mismatch(caseId, "position $what", "$a != $e")
        }
        eq("phase", actual.phase, golden.getString("phase"))
        eq("acting_seat", actual.actingSeat, golden.getInt("acting_seat"))
        eq("live_remaining", actual.liveRemaining, golden.getInt("live_remaining"))
        for (seat in 0..3) {
            val gs = golden.get("seats").get(seat)
            eq("seat$seat concealed", actual.seats[seat].concealed, intList(gs.get("concealed").get("exact")))
            val goldenMelds = gs.get("melds").get("exact")
            val actualMelds = actual.seats[seat].melds
            if (goldenMelds.size != actualMelds.size) {
                mismatch(caseId, "position seat$seat melds count", "${actualMelds.size} != ${goldenMelds.size}")
                continue
            }
            for ((mi, gm) in goldenMelds.withIndex()) {
                val am = actualMelds[mi]
                if (am.kind != gm.getString("kind") || am.tiles != intList(gm.get("tiles")) ||
                    am.claimed != nullableInt(gm.get("claimed")) ||
                    am.from != nullableInt(gm.get("from")) ||
                    am.order != nullableInt(gm.get("order"))
                ) {
                    mismatch(caseId, "position seat$seat meld$mi", "$am != $gm")
                }
            }
        }
    }

    // ---------------------------------------------------------------- json glue

    private fun nullableInt(value: JsonValue?): Int? =
        if (value == null || value.isNull) null else value.asInt()

    private fun intList(value: JsonValue): List<Int> = value.map { it.asInt() }

    private fun intMatrix(rows: Array<IntArray>): List<List<Int>> = rows.map { it.toList() }

    private fun intMatrixFromJson(value: JsonValue): List<List<Int>> = value.map { row -> intList(row) }

    private fun tilesFromJson(value: JsonValue?): List<Int>? {
        if (value == null || value.isNull) return null
        return if (value.isArray) value.map { it.asInt() } else parseTilesNotation(value.asString())
    }

    private fun claimedFromJson(value: JsonValue?): Int? {
        if (value == null || value.isNull) return null
        return if (value.isArray || value.isObject) null
        else if (value.isString) parseTilesNotation(value.asString()).firstOrNull()
        else value.asInt()
    }

    private fun requestFromJson(request: JsonValue): PracticeRequest {
        val target = request.get("target")
        val seats = mutableMapOf<Int, SeatObservation>()
        target.get("seats")?.let { seatsJson ->
            for (spec in seatsJson) {
                val key = spec.name
                val concealedJson = spec.get("concealed")?.get("exact")
                val meldsJson = spec.get("melds")?.get("exact")
                seats[key.toInt()] = SeatObservation(
                    concealed = tilesFromJson(concealedJson),
                    melds = if (meldsJson == null || meldsJson.isNull) null else meldsJson.map { meld ->
                        RequestMeld(
                            kind = meld.getString("kind"),
                            tiles = tilesFromJson(meld.get("tiles")).orEmpty(),
                            claimed = claimedFromJson(meld.get("claimed")),
                            from = nullableInt(meld.get("from")),
                            order = nullableInt(meld.get("order")),
                        )
                    },
                )
            }
        }
        val liveJson = target.get("live_remaining")
        val history = mutableListOf<HistoryEvent>()
        target.get("history")?.get("events")?.let { events ->
            for (event in events) {
                history += HistoryEvent(
                    seat = event.getInt("seat"),
                    payload = event.get("choice").getInt("payload"),
                )
            }
        }
        return PracticeRequest(
            version = request.getInt("version", 1),
            target = PracticeTarget(
                seats = seats,
                phase = target.get("phase")?.asString(),
                actingSeat = nullableInt(target.get("acting_seat")),
                dealer = nullableInt(target.get("dealer")),
                discarder = nullableInt(target.get("discarder")),
                allowChickenHands = if (target.hasChild("allow_chicken_hands") && !target.get("allow_chicken_hands").isNull) {
                    target.getBoolean("allow_chicken_hands")
                } else null,
                liveRemaining = if (liveJson == null || liveJson.isNull) null else LiveRemaining(
                    exact = nullableInt(liveJson.get("exact")),
                    min = nullableInt(liveJson.get("min")),
                    max = nullableInt(liveJson.get("max")),
                ),
                history = history,
            ),
        )
    }

    private fun boundaryFromJson(json: JsonValue): ReverseBoundary {
        val seats = json.get("seats").map { spec ->
            SeatBoundary(
                concealed = tilesFromJson(spec.get("concealed")).orEmpty(),
                melds = spec.get("melds").map { meld ->
                    ReverseMeld(
                        kind = meld.getString("kind"),
                        tiles = tilesFromJson(meld.get("tiles")).orEmpty().toMutableList(),
                        claimed = claimedFromJson(meld.get("claimed")),
                        from = nullableInt(meld.get("from")),
                        order = nullableInt(meld.get("order")),
                    )
                },
            )
        }
        return ReverseBoundary(
            phase = json.getString("phase"),
            actingSeat = json.getInt("acting_seat"),
            liveRemaining = json.getInt("live_remaining"),
            seats = seats,
        )
    }

    private fun visibleStepFromJson(json: JsonValue): VisibleStep {
        val eventJson = json.get("event")
        val event: ReverseEvent = if (eventJson.getString("kind") == "act") {
            ActEvent(
                seat = eventJson.getInt("seat"),
                choiceKind = eventJson.get("choice").getString("kind"),
                payload = eventJson.get("choice").getInt("payload"),
            )
        } else {
            ReactEvent(eventJson.get("bids").map { bid ->
                if (bid == null || bid.isNull) null
                else Bid(bid.getString("kind"), bid.getInt("payload"))
            })
        }
        val drawJson = json.get("draw")
        val draw = if (drawJson == null || drawJson.isNull) null else DrawInfo(
            seat = drawJson.getInt("seat"),
            tile = drawJson.getInt("tile"),
            kind = drawJson.getString("kind"),
        )
        val sourceJson = json.get("source")
        val source = if (sourceJson == null || sourceJson.isNull) null else SourceInfo(
            seat = sourceJson.getInt("seat"),
            tile = nullableInt(sourceJson.get("tile")),
            rob = sourceJson.getBoolean("rob", false),
        )
        return VisibleStep(event, draw, source)
    }
}
