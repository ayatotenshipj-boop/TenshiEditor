package com.tenshieditor.app.media

import android.content.Context
import android.graphics.Matrix
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.MatrixTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.data.PreviewQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class ProxyProfile(
    val tag: String,
    val maxShortSide: Int,
    val maxLongSide: Int,
    val targetFps: Float,
    val bitrateBps: Int,
)

private data class ProxyTask(
    val originalUri: String,
    val durationUs: Long,
    val profile: ProxyProfile,
    val cacheKey: String,
    val targetFile: File,
    val tempFile: File,
)

/**
 * Downscales any input clip to a hardware-friendly multiple-of-2 low-res proxy size while
 * preserving the exact source aspect ratio so preview framing matches native export 1:1.
 */
@UnstableApi
private class ProxyScaleEffect(
    private val maxShortSide: Int,
    private val maxLongSide: Int,
) : MatrixTransformation {
    private val identity = Matrix()

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val inW = inputWidth.coerceAtLeast(16)
        val inH = inputHeight.coerceAtLeast(16)
        val shortSide = min(inW, inH)
        val longSide = max(inW, inH)
        val scaleShort = maxShortSide.toFloat() / shortSide.toFloat()
        val scaleLong = maxLongSide.toFloat() / longSide.toFloat()
        val scale = min(1f, min(scaleShort, scaleLong))

        val outW = alignEven((inW * scale).roundToInt())
        val outH = alignEven((inH * scale).roundToInt())
        return Size(outW, outH)
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix = identity

    private fun alignEven(value: Int): Int {
        val clamped = value.coerceAtLeast(64)
        return ((clamped + 1) / 2) * 2
    }
}

/**
 * Generates and caches lightweight low-resolution 30fps H.264 preview proxies with short 0.5s
 * keyframe intervals (preserves audio as AAC when present) so dual-clip WIS playback and timeline
 * scrubbing remain fluid even when source clips are heavy 1080p60 or 4K files.
 *
 * IMPORTANT: Only preview players ([PreviewPlayer], [ClipTrimSpeedScreen]) consume proxies.
 * Final export ([Media3VideoExporter]) ALWAYS renders directly from the original native clip URIs.
 */
data class ProxyBuildProgress(
    val progressFraction: Float,
    val remainingCount: Int,
)

@OptIn(UnstableApi::class)
class PreviewProxyManager(
    private val context: Context,
    private val cacheManager: CacheManager,
    private val cacheLimitBytesProvider: () -> Long,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val pendingQueue = ArrayDeque<ProxyTask>()
    private val enqueuedKeys = HashSet<String>()
    private val failedAttempts = HashMap<String, Int>()
    private val readyByOriginalUri = LinkedHashMap<String, String>()

    private var activeTask: ProxyTask? = null
    private var activeTransformer: Transformer? = null
    private var activeTaskToken: Long = 0L
    private var progressRunnable: Runnable? = null
    private val progressHolder = ProgressHolder()
    private var pausedForExport: Boolean = false
    private var pausedForPlayback: Boolean = false
    private var lastQuality: PreviewQuality? = null

    private val _proxies = MutableStateFlow<Map<String, String>>(emptyMap())
    val proxies: StateFlow<Map<String, String>> = _proxies.asStateFlow()

    private val _isBuilding = MutableStateFlow(false)
    val isBuilding: StateFlow<Boolean> = _isBuilding.asStateFlow()

    private val _buildProgress = MutableStateFlow<ProxyBuildProgress?>(null)
    val buildProgress: StateFlow<ProxyBuildProgress?> = _buildProgress.asStateFlow()

    fun resolveUri(originalUri: String): String =
        _proxies.value[originalUri] ?: originalUri

    fun ensureProxies(
        clips: List<Pair<String, Long>>,
        quality: PreviewQuality,
    ) {
        val profile = profileFor(quality)
        mainHandler.post {
            if (lastQuality != null && lastQuality != quality) {
                cancelActiveAndClearQueueOnMain()
                readyByOriginalUri.clear()
                failedAttempts.clear()
                _proxies.value = emptyMap()
            }
            lastQuality = quality

            var mapChanged = false
            for ((uri, durationUs) in clips) {
                if (uri.isBlank()) continue
                val key = buildCacheKey(uri, durationUs, profile.tag)
                val targetFile = File(cacheManager.proxiesDir, "$key.mp4")
                if (targetFile.exists() && targetFile.length() > 1_024L) {
                    val fileUri = Uri.fromFile(targetFile).toString()
                    if (readyByOriginalUri[uri] != fileUri) {
                        readyByOriginalUri[uri] = fileUri
                        mapChanged = true
                    }
                    continue
                }
                if ((failedAttempts[key] ?: 0) >= MAX_PROXY_RETRIES || enqueuedKeys.contains(key)) continue
                if (activeTask?.cacheKey == key) continue

                enqueuedKeys.add(key)
                pendingQueue.addLast(
                    ProxyTask(
                        originalUri = uri,
                        durationUs = durationUs,
                        profile = profile,
                        cacheKey = key,
                        targetFile = targetFile,
                        tempFile = File(cacheManager.proxiesDir, "$key.tmp.mp4"),
                    )
                )
            }
            if (mapChanged) {
                _proxies.value = LinkedHashMap(readyByOriginalUri)
            }
            pumpNextOnMain()
        }
    }

    fun pauseForExport() {
        mainHandler.post {
            pausedForExport = true
            pauseActiveTaskOnMain()
        }
    }

    fun resumeAfterExport() {
        mainHandler.post {
            pausedForExport = false
            pumpNextOnMain()
        }
    }

    fun pauseForPlayback() {
        mainHandler.post {
            if (pausedForPlayback) return@post
            pausedForPlayback = true
            pauseActiveTaskOnMain()
        }
    }

    fun resumeAfterPlayback() {
        mainHandler.post {
            if (!pausedForPlayback) return@post
            pausedForPlayback = false
            pumpNextOnMain()
        }
    }

    /**
     * Called when [PreviewPlayer] encounters a playback error on a proxy URI (e.g. deleted or
     * corrupted file) so the broken mapping is evicted immediately and playback falls back cleanly.
     */
    fun reportProxyBroken(proxyFileUri: String) {
        mainHandler.post {
            val matchingKeys = readyByOriginalUri.entries
                .filter { it.value == proxyFileUri }
                .map { it.key }
            if (matchingKeys.isNotEmpty()) {
                matchingKeys.forEach { readyByOriginalUri.remove(it) }
                _proxies.value = LinkedHashMap(readyByOriginalUri)
            }
            runCatching {
                Uri.parse(proxyFileUri).path?.let { File(it).takeIf(File::exists)?.delete() }
            }
        }
    }

    fun invalidateCacheIndex() {
        mainHandler.post {
            cancelActiveAndClearQueueOnMain()
            readyByOriginalUri.clear()
            failedAttempts.clear()
            _proxies.value = emptyMap()
        }
    }

    fun release() {
        mainHandler.post {
            cancelActiveAndClearQueueOnMain()
            ioExecutor.shutdown()
        }
    }

    private fun stopProgressPollingOnMain() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
        _buildProgress.value = null
    }

    private fun startProgressPollingOnMain(token: Long) {
        stopProgressPollingOnMain()
        val runnable = object : Runnable {
            override fun run() {
                if (token != activeTaskToken) return
                val transformer = activeTransformer ?: return
                val state = runCatching { transformer.getProgress(progressHolder) }
                    .getOrDefault(Transformer.PROGRESS_STATE_UNAVAILABLE)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    _buildProgress.value = ProxyBuildProgress(
                        progressFraction = (progressHolder.progress / 100f).coerceIn(0f, 1f),
                        remainingCount = pendingQueue.size + 1,
                    )
                }
                if (token == activeTaskToken && activeTransformer != null) {
                    mainHandler.postDelayed(this, 350L)
                }
            }
        }
        progressRunnable = runnable
        mainHandler.postDelayed(runnable, 350L)
    }

    private fun pauseActiveTaskOnMain() {
        activeTaskToken++
        stopProgressPollingOnMain()
        val current = activeTask
        if (current != null) {
            val transformer = activeTransformer
            activeTransformer = null
            activeTask = null
            runCatching { transformer?.cancel() }
            if (current.tempFile.exists()) current.tempFile.delete()
            if (!enqueuedKeys.contains(current.cacheKey)) {
                enqueuedKeys.add(current.cacheKey)
                pendingQueue.addFirst(current)
            }
        }
        _isBuilding.value = false
    }

    private fun cancelActiveAndClearQueueOnMain() {
        activeTaskToken++
        stopProgressPollingOnMain()
        val transformer = activeTransformer
        activeTransformer = null
        val current = activeTask
        activeTask = null
        runCatching { transformer?.cancel() }
        if (current != null && current.tempFile.exists()) {
            current.tempFile.delete()
        }
        pendingQueue.clear()
        enqueuedKeys.clear()
        _isBuilding.value = false
    }

    private fun pumpNextOnMain() {
        if (pausedForExport || pausedForPlayback || activeTask != null) {
            _isBuilding.value = activeTask != null
            return
        }
        val next = pendingQueue.removeFirstOrNull()
        if (next == null) {
            _isBuilding.value = false
            return
        }
        enqueuedKeys.remove(next.cacheKey)

        // Check again if already completed on disk.
        if (next.targetFile.exists() && next.targetFile.length() > 1_024L) {
            readyByOriginalUri[next.originalUri] = Uri.fromFile(next.targetFile).toString()
            _proxies.value = LinkedHashMap(readyByOriginalUri)
            pumpNextOnMain()
            return
        }

        val mediaItem = MediaItem.fromUri(Uri.parse(next.originalUri))
        val token = ++activeTaskToken
        activeTask = next
        _isBuilding.value = true

        // #29: Probe disk cleanup and MediaExtractor audio track off the Main Thread.
        if (ioExecutor.isShutdown) {
            activeTask = null
            _isBuilding.value = false
            return
        }
        runCatching {
            ioExecutor.execute {
                val hasAudio = sourceHasAudioTrack(next.originalUri)
                cacheManager.proxiesDir.mkdirs()
                if (next.tempFile.exists()) next.tempFile.delete()
                mainHandler.post {
                    if (token != activeTaskToken || pausedForExport || pausedForPlayback) {
                        return@post
                    }
                    startProxyTransformerOnMain(next, mediaItem, hasAudio, token)
                }
            }
        }.onFailure { err ->
            android.util.Log.w("PreviewProxyManager", "Falha ao agendar proxy: ${err.message}")
            if (token == activeTaskToken) {
                activeTask = null
                _isBuilding.value = false
            }
        }
    }

    private fun startProxyTransformerOnMain(
        next: ProxyTask,
        mediaItem: MediaItem,
        hasAudio: Boolean,
        token: Long,
    ) {
        try {
            val videoEffects = listOf(
                ProxyScaleEffect(
                    maxShortSide = next.profile.maxShortSide,
                    maxLongSide = next.profile.maxLongSide,
                ),
                FrameDropEffect.createDefaultFrameDropEffect(next.profile.targetFps),
            )
            val editedItem = EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(!hasAudio)
                .setEffects(Effects(emptyList(), videoEffects))
                .build()

            val sequence = if (hasAudio) {
                EditedMediaItemSequence.withAudioAndVideoFrom(listOf(editedItem))
            } else {
                EditedMediaItemSequence.withVideoFrom(listOf(editedItem))
            }
            val composition = Composition.Builder(listOf(sequence))
                .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                .build()

            val encoderFactory = DefaultEncoderFactory.Builder(context.applicationContext)
                .setEnableFallback(true)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setiFrameIntervalSeconds(0.5f)
                        .setBitrate(next.profile.bitrateBps)
                        .build()
                )
                .build()

            val transformerBuilder = Transformer.Builder(context.applicationContext)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setEncoderFactory(encoderFactory)
            if (hasAudio) {
                transformerBuilder.setAudioMimeType(MimeTypes.AUDIO_AAC)
            }
            val transformer = transformerBuilder
                .addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (token != activeTaskToken) return
                            stopProgressPollingOnMain()
                            activeTransformer = null
                            activeTask = null
                            val ok = next.tempFile.exists() && next.tempFile.length() > 1_024L &&
                                (next.tempFile.renameTo(next.targetFile) || run {
                                    runCatching {
                                        next.tempFile.copyTo(next.targetFile, overwrite = true)
                                        next.tempFile.delete()
                                    }.isSuccess
                                })
                            if (ok) {
                                failedAttempts.remove(next.cacheKey)
                                readyByOriginalUri[next.originalUri] = Uri.fromFile(next.targetFile).toString()
                                _proxies.value = LinkedHashMap(readyByOriginalUri)
                                val protectedPaths = buildProtectedPathsSnapshotOnMain()
                                if (!ioExecutor.isShutdown) {
                                    runCatching {
                                        ioExecutor.execute {
                                            runCatching {
                                                cacheManager.enforceLimit(
                                                    limitBytes = cacheLimitBytesProvider(),
                                                    protectedPaths = protectedPaths,
                                                )
                                            }
                                        }
                                    }.onFailure { err ->
                                        android.util.Log.w("PreviewProxyManager", "enforceLimit ignorado: ${err.message}")
                                    }
                                }
                            } else {
                                if (next.tempFile.exists()) next.tempFile.delete()
                                recordFailureOnMain(next.cacheKey)
                            }
                            pumpNextOnMain()
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            if (token != activeTaskToken) return
                            stopProgressPollingOnMain()
                            android.util.Log.w(
                                "PreviewProxyManager",
                                "Erro ao gerar proxy (${next.cacheKey}): ${exportException.message}",
                            )
                            activeTransformer = null
                            activeTask = null
                            if (next.tempFile.exists()) next.tempFile.delete()
                            recordFailureOnMain(next.cacheKey)
                            pumpNextOnMain()
                        }
                    }
                )
                .build()

            activeTransformer = transformer
            transformer.start(composition, next.tempFile.absolutePath)
            startProgressPollingOnMain(token)
        } catch (err: Throwable) {
            stopProgressPollingOnMain()
            android.util.Log.w(
                "PreviewProxyManager",
                "Falha ao iniciar proxy (${next.cacheKey}): ${err.message}",
            )
            activeTransformer = null
            activeTask = null
            if (next.tempFile.exists()) next.tempFile.delete()
            recordFailureOnMain(next.cacheKey)
            pumpNextOnMain()
        }
    }

    private fun sourceHasAudioTrack(uriString: String): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context.applicationContext, Uri.parse(uriString), null)
            (0 until extractor.trackCount).any { idx ->
                extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)
                    .orEmpty()
                    .startsWith("audio/")
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun recordFailureOnMain(cacheKey: String) {
        failedAttempts[cacheKey] = (failedAttempts[cacheKey] ?: 0) + 1
    }

    private fun buildProtectedPathsSnapshotOnMain(): Set<String> {
        val paths = HashSet<String>(readyByOriginalUri.size + 2)
        for (uriStr in readyByOriginalUri.values) {
            runCatching { Uri.parse(uriStr).path }.getOrNull()?.let { paths.add(it) }
        }
        activeTask?.let {
            paths.add(it.targetFile.absolutePath)
            paths.add(it.tempFile.absolutePath)
        }
        return paths
    }

    companion object {
        private const val MAX_PROXY_RETRIES = 2
    }

    private fun profileFor(quality: PreviewQuality): ProxyProfile = when (quality) {
        PreviewQuality.LIGHT_540P -> ProxyProfile(
            tag = "360p30",
            maxShortSide = 360,
            maxLongSide = 640,
            targetFps = 30f,
            bitrateBps = 1_000_000,
        )
        PreviewQuality.AUTO -> ProxyProfile(
            tag = "480p30",
            maxShortSide = 480,
            maxLongSide = 854,
            targetFps = 30f,
            bitrateBps = 1_500_000,
        )
        PreviewQuality.SHARP -> ProxyProfile(
            tag = "720p30",
            maxShortSide = 720,
            maxLongSide = 1280,
            targetFps = 30f,
            bitrateBps = 2_600_000,
        )
    }

    private fun buildCacheKey(uri: String, durationUs: Long, tag: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$uri|$durationUs|$tag".toByteArray(Charsets.UTF_8))
        val hex = digest.take(12).joinToString("") { "%02x".format(it) }
        return "px_${tag}_$hex"
    }
}
