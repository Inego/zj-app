package inego.zungjunggame.android

import android.content.ComponentCallbacks2
import android.content.Context
import android.util.Log
import inego.zungjunggame.BuildConfig
import inego.zungjunggame.platform.CancelSignal
import inego.zungjunggame.platform.JvmPracticeGenerationRunner
import inego.zungjunggame.platform.JvmPracticePathRecoveryRunner
import inego.zungjunggame.platform.ReverseModelFetcher
import inego.zungjunggame.platform.ReverseModelManifest
import inego.zungjunggame.platform.ReverseModelStore
import inego.zungjunggame.practice.PracticePathRecoveryProvider
import inego.zungjunggame.practice.ReverseBackendProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Installs Pattern Practice on Android with on-demand model delivery from
 * `https://www.zungjung.org/models/reverse/v1/` (overridable via
 * `-PreverseModelsBaseUrl=...` for local testing).
 *
 * Models are stored under `noBackupFilesDir/reverse/v1/` so they persist
 * across restarts and app updates without counting against Android's 25 MB
 * Auto Backup quota. ORT reverse sessions are opened lazily from native file
 * paths (`createSession(path)`) on the worker thread and evicted on
 * [onTrimMemory] so they do not occupy ~150–250 MB of native RAM in the
 * background (active gameplay does not touch the reverse models).
 */
object AndroidReverseModels {
    private const val TAG = "ZJReverseModels"

    private val activeRunner = AtomicReference<WeakReference<JvmPracticeGenerationRunner>?>(null)

    @JvmStatic
    fun install(context: Context) {
        val baseUrl = BuildConfig.REVERSE_MODELS_BASE_URL.ifBlank {
            ReverseModelManifest.DEFAULT_BASE_URL
        }
        val storageDir = File(context.noBackupFilesDir, "reverse/${ReverseModelManifest.VERSION}")
        val fetcher = OkHttpReverseModelFetcher()
        val store = ReverseModelStore(
            storageDir = storageDir,
            baseUrl = baseUrl,
            fetcher = fetcher,
        )

        // Happy-path recovery shares the already-bundled coach ORT session
        // (serialized in OrtCpuInference); no extra downloads required.
        PracticePathRecoveryProvider.factory = { JvmPracticePathRecoveryRunner() }
        ReverseBackendProvider.enabled = true
        ReverseBackendProvider.unavailableReason = null
        ReverseBackendProvider.runnerFactory = {
            JvmPracticeGenerationRunner(store, threads = 1).also { runner ->
                activeRunner.set(WeakReference(runner))
            }
        }
        Log.i(TAG, "installed on-demand store dir=${storageDir.absolutePath} baseUrl=$baseUrl ready=${store.isReady()}")
    }

    /**
     * Releases cached native reverse ORT sessions when Android signals memory
     * pressure or the UI moves to the background. Safe to call on the main
     * thread; the next exercise generation transparently reloads from disk.
     */
    @JvmStatic
    fun onTrimMemory(level: Int) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        val runner = activeRunner.get()?.get() ?: return
        Log.i(TAG, "onTrimMemory(level=$level): evicting cached reverse ORT sessions")
        runner.trimMemory()
    }
}

internal class OkHttpReverseModelFetcher(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
) : ReverseModelFetcher {

    override fun fetch(
        url: String,
        destination: File,
        cancelSignal: CancelSignal,
        onChunkBytes: (Long) -> Unit,
    ) {
        if (cancelSignal.isCancelled) {
            throw CancellationException("Reverse model download cancelled")
        }
        val request = Request.Builder()
            .url(url)
            .get()
            .build()
        val call = client.newCall(request)
        cancelSignal.setOnCancel { call.cancel() }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} downloading ${url.substringAfterLast('/')}")
                }
                val body = response.body
                val buffer = ByteArray(BUFFER_BYTES)
                body.byteStream().use { input ->
                    FileOutputStream(destination).use { output ->
                        while (true) {
                            if (cancelSignal.isCancelled) {
                                throw CancellationException("Reverse model download cancelled")
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read > 0) {
                                output.write(buffer, 0, read)
                                onChunkBytes(read.toLong())
                            }
                        }
                        output.flush()
                    }
                }
            }
        } catch (error: IOException) {
            if (cancelSignal.isCancelled) {
                throw CancellationException("Reverse model download cancelled")
            }
            throw error
        } finally {
            cancelSignal.setOnCancel(null)
        }
    }

    companion object {
        private const val BUFFER_BYTES = 32 * 1024
    }
}
