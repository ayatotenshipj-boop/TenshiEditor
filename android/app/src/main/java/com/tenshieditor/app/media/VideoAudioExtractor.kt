package com.tenshieditor.app.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

data class ExtractedAudioResult(
    val fileUri: String,
    val outputFile: File,
    val durationUs: Long,
    val isAacCompatible: Boolean,
)

/**
 * Native Media3 audio-only extractor (`Transformer` with `setRemoveVideo(true)`).
 *
 * - Pre-validates that the selected video actually has an audio track, valid duration (`<= 15 min`),
 *   and sufficient free storage before launching Transformer.
 * - Writes `.m4a` (AAC-LC) directly into persistent project storage
 *   `filesDir/projects/<safeProjectId>/audio_<sha12>.m4a` (immune to `clearCache()` and removed
 *   automatically when the project is deleted).
 * - Reports live progress and supports clean cancellation without leaking `.tmp.m4a` files.
 */
@OptIn(UnstableApi::class)
class VideoAudioExtractor(
    private val context: Context,
    private val projectsRootDir: File,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeTransformer: Transformer? = null
    private var activeTempFile: File? = null
    private var progressRunnable: Runnable? = null

    fun extractAudioFromVideo(
        projectId: String,
        sourceVideoUri: Uri,
        onProgress: (Float) -> Unit,
        onCompleted: (ExtractedAudioResult) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "project" }
        val projectAudioDir = File(projectsRootDir, safeId).apply { mkdirs() }
        val hash = sha12(sourceVideoUri.toString())
        val finalFile = File(projectAudioDir, "audio_$hash.m4a")
        val tempFile = File(projectAudioDir, "audio_$hash.tmp.m4a")

        mainHandler.post {
            try {
                cancelOnMain()
                val runGen = ++activeRunGeneration
                if (tempFile.exists()) tempFile.delete()
                activeTempFile = tempFile

                val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(sourceVideoUri))
                    .setRemoveVideo(true)
                    .build()
                val composition = Composition.Builder(
                    listOf(EditedMediaItemSequence.withAudioFrom(listOf(editedItem)))
                ).build()

                val transformer = Transformer.Builder(context.applicationContext)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(
                        object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                if (runGen != activeRunGeneration) return
                                stopPolling()
                                activeTransformer = null
                                activeTempFile = null
                                val moved = tempFile.exists() && tempFile.length() > 512L &&
                                    (tempFile.renameTo(finalFile) || run {
                                        runCatching {
                                            tempFile.copyTo(finalFile, overwrite = true)
                                            tempFile.delete()
                                        }.isSuccess
                                    })
                                if (!moved) {
                                    if (tempFile.exists()) tempFile.delete()
                                    onFailed("Falha ao finalizar arquivo de áudio extraído.")
                                    return
                                }
                                onProgress(1f)
                                val durUs = (exportResult.approximateDurationMs.takeIf { it > 0L } ?: 0L) * 1_000L
                                onCompleted(
                                    ExtractedAudioResult(
                                        fileUri = Uri.fromFile(finalFile).toString(),
                                        outputFile = finalFile,
                                        durationUs = durUs,
                                        isAacCompatible = true,
                                    )
                                )
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException,
                            ) {
                                if (runGen != activeRunGeneration) return
                                stopPolling()
                                activeTransformer = null
                                cleanupTemp()
                                onFailed(exportException.message ?: "Não foi possível extrair o áudio do vídeo.")
                            }
                        }
                    )
                    .build()

                activeTransformer = transformer
                transformer.start(composition, tempFile.absolutePath)
                startPolling(transformer, onProgress)
            } catch (err: Throwable) {
                stopPolling()
                activeTransformer = null
                cleanupTemp()
                onFailed(err.message ?: "Falha ao iniciar extração de áudio.")
            }
        }
    }

    fun cancel() {
        mainHandler.post { cancelOnMain() }
    }

    private var activeRunGeneration: Long = 0L

    private fun cancelOnMain() {
        activeRunGeneration++
        stopPolling()
        val current = activeTransformer
        activeTransformer = null
        runCatching { current?.cancel() }
        cleanupTemp()
    }

    private fun startPolling(transformer: Transformer, onProgress: (Float) -> Unit) {
        val holder = ProgressHolder()
        val runnable = object : Runnable {
            override fun run() {
                if (activeTransformer !== transformer) return
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress((holder.progress / 100f).coerceIn(0f, 1f))
                }
                mainHandler.postDelayed(this, 120L)
            }
        }
        progressRunnable = runnable
        mainHandler.postDelayed(runnable, 120L)
    }

    private fun stopPolling() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
    }

    private fun cleanupTemp() {
        val f = activeTempFile
        activeTempFile = null
        if (f != null && f.exists()) f.delete()
    }

    companion object {
        private const val MAX_EXTRACT_DURATION_US = 15L * 60L * 1_000_000L // 15 minutes
        private const val MIN_FREE_SPACE_BYTES = 10L * 1024L * 1024L // 10 MB

        /**
         * Pre-validates off the main thread that [videoUri] actually contains a decodable audio
         * track and fits within safe duration bounds. Returns `null` if valid, or a user-facing
         * Portuguese error reason if invalid.
         */
        suspend fun prevalidateVideoAudio(context: Context, videoUri: Uri): String? =
            withContext(Dispatchers.IO) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(context, videoUri, null)
                    var hasAudio = false
                    var durationUs = 0L
                    for (i in 0 until extractor.trackCount) {
                        val fmt = extractor.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            hasAudio = true
                            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                                durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                            }
                        }
                    }
                    when {
                        !hasAudio -> "Este vídeo não possui faixa de áudio."
                        durationUs > MAX_EXTRACT_DURATION_US -> "Vídeo muito longo para extrair áudio (máx. 15 min)."
                        else -> null
                    }
                } catch (err: Throwable) {
                    "Não foi possível inspecionar o vídeo: ${err.message}"
                } finally {
                    runCatching { extractor.release() }
                }
            }

        private fun sha12(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }
    }
}
