package inego.zungjunggame.platform

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReverseModelStoreTest {

    @Test
    fun manifestMatchesBundledDesktopReverseGraphs() {
        val loader = ReverseModelStoreTest::class.java.classLoader
        assertEquals(OrtReverseInference.GRAPHS, ReverseModelManifest.ENTRIES.map { it.graphName })
        for (entry in ReverseModelManifest.ENTRIES) {
            val stream = requireNotNull(loader.getResourceAsStream("reverse/${entry.fileName}")) {
                "missing bundled resource reverse/${entry.fileName}"
            }
            val bytes = stream.use { it.readBytes() }
            assertEquals(entry.sizeBytes, bytes.size.toLong(), "size mismatch for ${entry.fileName}")
            assertEquals(entry.sha256, sha256(bytes), "SHA-256 mismatch for ${entry.fileName}")
        }
    }

    @Test
    fun downloadsVerifiesAndCachesAcrossCalls() {
        val root = Files.createTempDirectory("zj-reverse-store").toFile()
        try {
            val payloads = mapOf(
                "a.onnx" to "alpha-model-bytes".encodeToByteArray(),
                "b.onnx" to "beta-model-payload-12345".encodeToByteArray(),
            )
            val entries = payloads.map { (name, bytes) ->
                ReverseModelManifest.Entry(name.removeSuffix(".onnx"), name, bytes.size.toLong(), sha256(bytes))
            }
            val total = entries.sumOf { it.sizeBytes }
            val fetched = mutableListOf<String>()
            val store = ReverseModelStore(
                storageDir = File(root, "reverse/v1"),
                baseUrl = "https://www.zungjung.org/models/reverse/v1",
                fetcher = { url, dest, _, onChunk ->
                    fetched += url
                    val bytes = payloads.getValue(url.substringAfterLast('/'))
                    dest.writeBytes(bytes)
                    onChunk(bytes.size.toLong())
                },
                entries = entries,
            )

            assertFalse(store.isReady())
            val progress = mutableListOf<Pair<Long, Long>>()
            val dir = store.ensureReady { loaded, tot -> progress += loaded to tot }
            assertEquals(File(root, "reverse/v1"), dir)
            assertTrue(store.isReady())
            assertEquals(
                listOf(
                    "https://www.zungjung.org/models/reverse/v1/a.onnx",
                    "https://www.zungjung.org/models/reverse/v1/b.onnx",
                ),
                fetched,
            )
            assertEquals(0L to total, progress.first())
            assertEquals(total to total, progress.last())

            // Second call uses the verified marker without hitting the fetcher.
            fetched.clear()
            progress.clear()
            store.ensureReady { loaded, tot -> progress += loaded to tot }
            assertTrue(fetched.isEmpty())
            assertTrue(progress.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun resumesAfterFailureAndCleansUpStaleVersions() {
        val root = Files.createTempDirectory("zj-reverse-resume").toFile()
        try {
            val staleDir = File(root, "reverse/v0").apply {
                mkdirs()
                File(this, "old.onnx").writeText("stale")
            }
            val payloads = mapOf(
                "a.onnx" to "first-graph".encodeToByteArray(),
                "b.onnx" to "second-graph".encodeToByteArray(),
            )
            val entries = payloads.map { (name, bytes) ->
                ReverseModelManifest.Entry(name.removeSuffix(".onnx"), name, bytes.size.toLong(), sha256(bytes))
            }
            var failSecond = true
            val fetched = mutableListOf<String>()
            val store = ReverseModelStore(
                storageDir = File(root, "reverse/v1"),
                baseUrl = "https://www.zungjung.org/models/reverse/v1/",
                fetcher = { url, dest, _, onChunk ->
                    val name = url.substringAfterLast('/')
                    fetched += name
                    if (name == "b.onnx" && failSecond) {
                        dest.writeBytes("partial".encodeToByteArray())
                        throw IOException("simulated drop")
                    }
                    val bytes = payloads.getValue(name)
                    dest.writeBytes(bytes)
                    onChunk(bytes.size.toLong())
                },
                entries = entries,
            )

            assertFailsWith<IOException> { store.ensureReady() }
            assertFalse(store.isReady())
            assertFalse(staleDir.exists(), "old version directory should be pruned")
            assertFalse(File(store.storageDir, "b.onnx.part").exists(), "failed .part must be deleted")
            assertEquals(listOf("a.onnx", "b.onnx"), fetched)

            // Retry skips the already-verified a.onnx and fetches only b.onnx.
            fetched.clear()
            failSecond = false
            store.ensureReady()
            assertTrue(store.isReady())
            assertEquals(listOf("b.onnx"), fetched)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsCorruptShaAndHonorsCancelSignal() {
        val root = Files.createTempDirectory("zj-reverse-corrupt").toFile()
        try {
            val good = "exact-length".encodeToByteArray()
            val bad = "WRONG-length".encodeToByteArray()
            val entries = listOf(
                ReverseModelManifest.Entry("a", "a.onnx", good.size.toLong(), sha256(good)),
            )
            val corruptStore = ReverseModelStore(
                storageDir = File(root, "corrupt/v1"),
                baseUrl = "https://www.zungjung.org/models/reverse/v1/",
                fetcher = { _, dest, _, onChunk ->
                    dest.writeBytes(bad)
                    onChunk(bad.size.toLong())
                },
                entries = entries,
            )
            val err = assertFailsWith<IOException> { corruptStore.ensureReady() }
            assertTrue(err.message.orEmpty().contains("SHA-256 mismatch"))
            assertFalse(corruptStore.isReady())
            assertFalse(File(corruptStore.storageDir, "a.onnx").exists())

            val hookFired = AtomicBoolean(false)
            val signal = CancelSignal()
            signal.setOnCancel { hookFired.set(true) }
            signal.cancel()
            assertTrue(hookFired.get())
            assertFailsWith<CancellationException> { corruptStore.ensureReady(signal) }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
