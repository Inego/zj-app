package inego.zungjunggame.platform

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Cooperative cancellation signal that also triggers an optional abort hook
 * (such as `okhttp3.Call.cancel()`) immediately when [cancel] is called from
 * another thread.
 */
class CancelSignal {
    private val cancelled = AtomicBoolean(false)
    private val hook = AtomicReference<(() -> Unit)?>(null)

    val isCancelled: Boolean
        get() = cancelled.get()

    fun setOnCancel(action: (() -> Unit)?) {
        hook.set(action)
        if (cancelled.get() && action != null) {
            runCatching { action() }
        }
    }

    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            hook.getAndSet(null)?.let { action -> runCatching { action() } }
        }
    }
}

/** Downloads one remote model file to [destination], reporting chunk byte deltas. */
fun interface ReverseModelFetcher {
    fun fetch(
        url: String,
        destination: File,
        cancelSignal: CancelSignal,
        onChunkBytes: (Long) -> Unit,
    )
}

/**
 * On-demand local cache for the five reverse ONNX graphs on Android (and JVM
 * tests). Files are stored under a versioned directory (on Android inside
 * `noBackupFilesDir/reverse/<version>` so Auto Backup never tries to upload
 * 41 MiB), downloaded atomically via `.part` staging files, and verified by
 * exact byte length and SHA-256 before moving into place.
 *
 * A `.verified` marker is written only after every manifest entry is verified,
 * so subsequent launches skip both network I/O and re-hashing. Interrupted
 * downloads keep already-verified graphs and resume only the remaining ones.
 */
class ReverseModelStore(
    val storageDir: File,
    baseUrl: String,
    private val fetcher: ReverseModelFetcher,
    private val entries: List<ReverseModelManifest.Entry> = ReverseModelManifest.ENTRIES,
) {
    private val normalizedBaseUrl: String = baseUrl.trimEnd('/') + "/"
    private val totalBytes: Long = entries.sumOf { it.sizeBytes }
    private val markerFile: File = File(storageDir, VERIFIED_MARKER)
    private val expectedFingerprint: String = ReverseModelManifest.fingerprint(entries)

    /** Fast local readiness check (no network, no SHA-256 hashing). */
    fun isReady(): Boolean {
        if (!markerFile.isFile) return false
        val markerText = runCatching { markerFile.readText(Charsets.UTF_8) }.getOrNull() ?: return false
        if (markerText != expectedFingerprint) return false
        return entries.all { entry ->
            val file = File(storageDir, entry.fileName)
            file.isFile && file.length() == entry.sizeBytes
        }
    }

    /**
     * Ensures every manifest file exists locally and matches its pinned size
     * and SHA-256 digest, downloading any missing or corrupted graphs.
     *
     * Calls [onProgress] with `(loadedBytes, totalBytes)` only when at least
     * one graph must be downloaded; returns [storageDir] immediately when
     * [isReady] already holds.
     */
    fun ensureReady(
        cancelSignal: CancelSignal = CancelSignal(),
        onProgress: (loadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File {
        if (isReady()) return storageDir
        if (!storageDir.exists() && !storageDir.mkdirs()) {
            throw IOException("Cannot create reverse model directory: ${storageDir.absolutePath}")
        }
        cleanupStaleArtifacts()

        // Reuse any graphs that already finished in an earlier interrupted run.
        val valid = LinkedHashSet<String>()
        var completedBytes = 0L
        for (entry in entries) {
            if (cancelSignal.isCancelled) throw CancellationException("Reverse model download cancelled")
            val target = File(storageDir, entry.fileName)
            if (target.isFile && target.length() == entry.sizeBytes && sha256Hex(target) == entry.sha256) {
                valid += entry.fileName
                completedBytes += entry.sizeBytes
            } else if (target.exists()) {
                target.delete()
            }
        }

        if (valid.size == entries.size) {
            writeVerifiedMarker()
            return storageDir
        }

        onProgress(completedBytes, totalBytes)
        for (entry in entries) {
            if (entry.fileName in valid) continue
            if (cancelSignal.isCancelled) throw CancellationException("Reverse model download cancelled")

            val target = File(storageDir, entry.fileName)
            val part = File(storageDir, "${entry.fileName}$PART_SUFFIX")
            part.delete()

            val url = normalizedBaseUrl + entry.fileName
            var fileDownloaded = 0L
            try {
                fetcher.fetch(url, part, cancelSignal) { delta ->
                    if (delta > 0L) {
                        fileDownloaded += delta
                        onProgress((completedBytes + fileDownloaded).coerceAtMost(totalBytes), totalBytes)
                    }
                }
                if (cancelSignal.isCancelled) {
                    throw CancellationException("Reverse model download cancelled")
                }
                val actualSize = part.length()
                if (actualSize != entry.sizeBytes) {
                    throw IOException(
                        "${entry.fileName}: size mismatch (got $actualSize B, expected ${entry.sizeBytes} B)",
                    )
                }
                val actualHash = sha256Hex(part)
                if (actualHash != entry.sha256) {
                    throw IOException(
                        "${entry.fileName}: SHA-256 mismatch (got $actualHash, expected ${entry.sha256})",
                    )
                }
                moveIntoPlace(part, target)
                completedBytes += entry.sizeBytes
                onProgress(completedBytes, totalBytes)
            } catch (error: Throwable) {
                part.delete()
                throw error
            }
        }

        writeVerifiedMarker()
        return storageDir
    }

    private fun cleanupStaleArtifacts() {
        storageDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(PART_SUFFIX)) {
                file.delete()
            }
        }
        // If the parent is our dedicated `reverse` root, remove retired versions
        // (e.g. `v0`) so an upgrade never strands 41 MiB of dead weights on disk.
        val parent = storageDir.parentFile
        if (parent != null && parent.name == "reverse") {
            parent.listFiles()?.forEach { sibling ->
                if (sibling.isDirectory && sibling.name != storageDir.name) {
                    sibling.deleteRecursively()
                }
            }
        }
    }

    private fun writeVerifiedMarker() {
        val part = File(storageDir, "$VERIFIED_MARKER$PART_SUFFIX")
        part.writeText(expectedFingerprint, Charsets.UTF_8)
        moveIntoPlace(part, markerFile)
    }

    private fun moveIntoPlace(source: File, target: File) {
        if (target.exists() && !target.delete()) {
            throw IOException("Cannot replace existing file: ${target.absolutePath}")
        }
        if (!source.renameTo(target)) {
            throw IOException("Cannot move ${source.name} into ${target.absolutePath}")
        }
    }

    companion object {
        private const val VERIFIED_MARKER = ".verified"
        private const val PART_SUFFIX = ".part"
        private const val HASH_BUFFER_BYTES = 32 * 1024
        private val HEX = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
        )

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val bytes = digest.digest()
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX[v ushr 4]
                out[i * 2 + 1] = HEX[v and 0x0F]
            }
            return String(out)
        }
    }
}
