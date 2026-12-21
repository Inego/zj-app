package inego.zungjunggame.platform

import com.badlogic.gdx.utils.JsonReader
import com.badlogic.gdx.utils.JsonValue
import inego.zungjunggame.practice.BidChoice
import inego.zungjunggame.practice.F32Tensor
import inego.zungjunggame.practice.HistoryEvent
import inego.zungjunggame.practice.LiveRemaining
import inego.zungjunggame.practice.PracticeDeal
import inego.zungjunggame.practice.PracticeLine
import inego.zungjunggame.practice.PracticeRequest
import inego.zungjunggame.practice.PracticeTarget
import inego.zungjunggame.practice.PracticeTraceSerializer
import inego.zungjunggame.practice.RequestMeld
import inego.zungjunggame.practice.RevDraw
import inego.zungjunggame.practice.ReverseGenerator
import inego.zungjunggame.practice.SeatObservation
import inego.zungjunggame.practice.parseTilesNotation
import java.io.File as JavaFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume

/**
 * Task 2.3 e2e: pure-Kotlin + ORT generation on the exact 20 stratified
 * Task 2.1 benchmark requests, in-process verification, and (when
 * `zj.zjpracticeBin` is set) a Rust `record`+`verify` cross-check of every
 * generated line. Skipped cleanly without `-PreverseOnnxDir` + `-PreverseItems`.
 */
class ReverseGeneratorE2ETest {

    private data class Item(val id: String, val population: String, val wall: String?, val requestJson: JsonValue)

    @Test
    fun reverseGeneratorEndToEnd() {
        val onnxDirPath = System.getProperty("zj.reverseOnnxDir")
        val itemsPath = System.getProperty("zj.reverseItems")
        Assume.assumeTrue("zj.reverseOnnxDir/zj.reverseItems not provided",
            !onnxDirPath.isNullOrEmpty() && !itemsPath.isNullOrEmpty())
        Assume.assumeTrue("onnx dir missing: $onnxDirPath", JavaFile(onnxDirPath).isDirectory)
        Assume.assumeTrue("items missing: $itemsPath", JavaFile(itemsPath).isFile)

        val items = select20(JavaFile(itemsPath).readLines(Charsets.UTF_8).filter { it.isNotBlank() })
        assertEquals(20, items.size)

        val backend = OrtReverseInference(JavaFile(onnxDirPath), threads = 1)
        val results = mutableListOf<Pair<Item, ReverseGenerator.GenerateResult>>()
        val latenciesMs = mutableListOf<Double>()
        try {
            for ((idx, item) in items.withIndex()) {
                val request = requestFromJson(item.requestJson)
                val seed = 20261221L + 7919L * idx
                val started = System.nanoTime()
                val result = ReverseGenerator.generate(
                    backend = backend,
                    request = request,
                    seed = seed,
                    maxAttempts = 150,
                    allowChickenDefault = true,
                    originStrategy = "predicted",
                    samples = 1,
                )
                val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
                latenciesMs += elapsedMs
                results += item to result
                println(
                    "e2e ${item.id}: status=${result.status} attempts=${result.attemptsUsed} " +
                        "tokens=${result.tokens} elapsedMs=${"%.1f".format(elapsedMs)} " +
                        "internalMs=${result.elapsedMs} rejections=${result.rejections}",
                )
                assertEquals("verified", result.status, "${item.id} not verified: ${result.rejections}")
                assertEquals(1, result.traces.size)
            }
        } finally {
            backend.dispose()
        }

        // Rust cross-check (optional).
        val binPath = System.getProperty("zj.zjpracticeBin")
        var rustChecked = 0
        if (!binPath.isNullOrEmpty() && JavaFile(binPath).isFile) {
            for ((item, result) in results) {
                val trace = result.traces.single()
                val line = PracticeLine(trace.deal, trace.events, start = 0, cut = trace.events.size)
                rustCrossCheck(JavaFile(binPath), item, line, trace.draws, seed = 20261221L, result = result)
                rustChecked++
            }
        } else {
            println("e2e rust cross-check skipped (zj.zjpracticeBin unset/missing)")
        }

        val sorted = latenciesMs.sorted()
        fun pct(p: Double): Double = sorted[minOf(sorted.lastIndex, (p * sorted.size).toInt())]
        val attempts = results.map { it.second.attemptsUsed }
        val rejectionTotals = mutableMapOf<String, Int>()
        for ((_, result) in results) {
            for ((reason, count) in result.rejections) {
                rejectionTotals[reason] = (rejectionTotals[reason] ?: 0) + count
            }
        }
        val topRejections = rejectionTotals.entries.sortedByDescending { it.value }.take(5)
        println(
            "e2e summary: verified=${results.count { it.second.status == "verified" }}/20 " +
                "rustChecked=$rustChecked attemptsMean=${attempts.average()} attemptsMax=${attempts.max()} " +
                "latencyMs p50=${"%.1f".format(pct(0.5))} p95=${"%.1f".format(pct(0.95))} " +
                "mean=${"%.1f".format(latenciesMs.average())} total=${"%.1f".format(latenciesMs.sum())} " +
                "topRejections=$topRejections",
        )
        assertTrue(results.all { it.second.status == "verified" })
    }

    private fun select20(lines: List<String>): List<Item> {
        val items = lines.map { line ->
            val json = JsonReader().parse(line)
            Item(
                id = json.getString("id"),
                population = json.getString("population"),
                wall = json.get("wall")?.asString(),
                requestJson = json.get("request"),
            )
        }
        val out = mutableListOf<Item>()
        for ((pop, wall) in listOf(
            "ordinary" to "omitted", "ordinary" to "exact", "ordinary" to "range",
            "boundaries" to "exact", "rare" to null,
        )) {
            out += items.filter { it.population == pop && (wall == null || it.wall == wall) }.take(4)
        }
        return out
    }

    private fun rustCrossCheck(
        bin: JavaFile,
        item: Item,
        line: PracticeLine,
        draws: List<RevDraw>,
        seed: Long,
        result: ReverseGenerator.GenerateResult,
    ) {
        val dir = java.nio.file.Files.createTempDirectory("zj-e2e-").toFile()
        try {
            val lineFile = JavaFile(dir, "line.json")
            lineFile.writeText(
                PracticeTraceSerializer.lineToJson(line, seed = seed, attempt = result.attemptsUsed),
                Charsets.UTF_8,
            )
            val recordOut = runProcess(bin, "record", lineFile.absolutePath)
            assertTrue(!recordOut.contains("\"status\""),
                "${item.id}: Rust record rejected Kotlin line: $recordOut")
            val trace = JsonReader().parse(recordOut)
            val rustDraws = trace["steps"].mapNotNull { step ->
                val draw = step["draw"]
                if (draw == null || draw.isNull) null
                else RevDraw(draw.getInt("seat"), draw.getInt("tile"), draw.getString("kind"))
            }
            assertEquals(draws, rustDraws, "${item.id}: Rust/Kotlin draw sequence differs")
            val traceFile = JavaFile(dir, "trace.json")
            traceFile.writeText(recordOut, Charsets.UTF_8)
            val requestFile = JavaFile(dir, "request.json")
            requestFile.writeText(item.requestJson.toJson(com.badlogic.gdx.utils.JsonWriter.OutputType.json), Charsets.UTF_8)
            val verifyOut = runProcess(bin, "verify", requestFile.absolutePath, traceFile.absolutePath)
            val verified = JsonReader().parse(verifyOut)
            assertEquals("verified", verified.getString("status"), "${item.id}: Rust verify: $verifyOut")
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun runProcess(bin: JavaFile, vararg args: String): String {
        val process = ProcessBuilder(listOf(bin.absolutePath) + args.toList())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        val exit = process.waitFor()
        check(exit == 0) { "zjpractice ${args.joinToString(" ")} exited $exit: $output" }
        return output
    }

    // ------------------------------------------------------------ request JSON

    private fun nullableInt(value: JsonValue?): Int? =
        if (value == null || value.isNull) null else value.asInt()

    private fun tilesFromJson(value: JsonValue?): List<Int>? {
        if (value == null || value.isNull) return null
        return if (value.isArray) value.map { it.asInt() } else parseTilesNotation(value.asString())
    }

    private fun claimedFromJson(value: JsonValue?): Int? {
        if (value == null || value.isNull) return null
        return if (value.isString) parseTilesNotation(value.asString()).firstOrNull() else value.asInt()
    }

    private fun requestFromJson(request: JsonValue): PracticeRequest {
        val target = request.get("target")
        val seats = mutableMapOf<Int, SeatObservation>()
        target.get("seats")?.let { seatsJson ->
            for (spec in seatsJson) {
                seats[spec.name.toInt()] = SeatObservation(
                    concealed = tilesFromJson(spec.get("concealed")?.get("exact")),
                    melds = spec.get("melds")?.get("exact")?.let { meldsJson ->
                        if (meldsJson.isNull) null else meldsJson.map { meld ->
                            RequestMeld(
                                kind = meld.getString("kind"),
                                tiles = tilesFromJson(meld.get("tiles")).orEmpty(),
                                claimed = claimedFromJson(meld.get("claimed")),
                                from = nullableInt(meld.get("from")),
                                order = nullableInt(meld.get("order")),
                            )
                        }
                    },
                )
            }
        }
        val liveJson = target.get("live_remaining")
        val history = mutableListOf<HistoryEvent>()
        target.get("history")?.get("events")?.let { events ->
            for (event in events) {
                history += HistoryEvent(event.getInt("seat"), event.get("choice").getInt("payload"))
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
                allowChickenHands = if (target.hasChild("allow_chicken_hands") &&
                    !target.get("allow_chicken_hands").isNull
                ) target.getBoolean("allow_chicken_hands") else null,
                liveRemaining = if (liveJson == null || liveJson.isNull) null else LiveRemaining(
                    exact = nullableInt(liveJson.get("exact")),
                    min = nullableInt(liveJson.get("min")),
                    max = nullableInt(liveJson.get("max")),
                ),
                history = history,
            ),
        )
    }
}
