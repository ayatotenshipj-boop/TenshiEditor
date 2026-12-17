package com.tenshieditor.app.media

import android.content.Context
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.roundToLong

enum class ActivePreviewPaneMode {
    NONE,
    BOX_SPLIT,
    WINNER_ON_A,
    WINNER_ON_B,
}

@Immutable
data class PreviewRenderState(
    val isSlotAReady: Boolean = false,
    val isSlotBReady: Boolean = false,
    val paneMode: ActivePreviewPaneMode = ActivePreviewPaneMode.NONE,
)

private data class TransformCacheKey(
    val viewW: Int,
    val viewH: Int,
    val videoW: Int,
    val videoH: Int,
    val pixelRatioBits: Int,
    val isBoxMode: Boolean,
    val cropYBits: Int,
    val scaleBits: Int,
    val txBits: Int,
    val tyBits: Int,
)

/**
 * Low-latency, dual-decoder lifecycle-aware Media3 preview engine (`<= 2` HW video decoders):
 *
 * - Keeps `videoPlayerA` and `videoPlayerB` warm across `BoxSplit <-> Winner A / Winner B` beat cuts
 *   (zero codec tear-down, zero `prepare()` stalls, zero black-flash frames).
 * - Uses `VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF` to prevent 120Hz/60Hz display mode switch jank on
 *   high-refresh OLED devices (e.g. Galaxy A34 5G).
 * - Uses lean local-file `DefaultLoadControl` buffers (`1.5s..5s`, `100ms` playback start) and
 *   `setMediaItem(item, initialPosMs)` so seeks never double-decode frame 0.
 * - Caches TextureView [Matrix] keys so `setTransform` is never called redundantly at 60Hz.
 * - Shares [GeometryTransformMapper.computeBoxSlotFraming] and [GeometryTransformMapper.computeWinnerFraming]
 *   1:1 with [Media3VideoExporter].
 */
@OptIn(UnstableApi::class)
class PreviewPlayer(
    private val context: Context,
    private val onLifecyclePaused: () -> Unit = {},
) : DefaultLifecycleObserver {

    private var videoPlayerA: ExoPlayer? = null
    private var videoPlayerB: ExoPlayer? = null
    private var audioPlayer: ExoPlayer? = null

    private var textureViewA: TextureView? = null
    private var textureViewB: TextureView? = null
    private var layoutListenerA: View.OnLayoutChangeListener? = null
    private var layoutListenerB: View.OnLayoutChangeListener? = null

    private var currentVideoUriA: String? = null
    private var currentVideoUriB: String? = null
    private var currentAudioUri: String? = null

    private var videoSizeA: VideoSize = VideoSize.UNKNOWN
    private var videoSizeB: VideoSize = VideoSize.UNKNOWN

    private var activeWinnerCrop: CropTransform = CropTransform(1f, 0f, 0f)
    private var activeBoxCropYA: Float? = null
    private var activeBoxCropYB: Float? = null
    private var activeWinnerOnB: Boolean = false

    private var currentSpeedA: Float = 1f
    private var currentSpeedB: Float = 1f

    private var lastTransformKeyA: TransformCacheKey? = null
    private var lastTransformKeyB: TransformCacheKey? = null

    private var lastScrubSeekMs: Long = 0L
    private var lastPlaybackResyncMs: Long = 0L
    private var isScrubbingMode: Boolean = false
    private var lastSyncedSlotId: String? = null
    private var lastSyncedSlotKind: SlotKind? = null
    private var lastWasPlaying: Boolean = false

    private var lastSyncProject: ProjectState? = null
    private var lastSyncSlot: TimelineSlot? = null
    private var lastSyncFrame: Long = 0L
    private var lastSyncFps: Int = 60

    private val _renderState = MutableStateFlow(PreviewRenderState())
    val renderState: StateFlow<PreviewRenderState> = _renderState.asStateFlow()

    fun attachTextureViewA(view: TextureView) {
        if (textureViewA === view) return
        detachTextureViewA(textureViewA)
        textureViewA = view
        lastTransformKeyA = null
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyTransformA()
        }
        layoutListenerA = listener
        view.addOnLayoutChangeListener(listener)
        videoPlayerA?.setVideoTextureView(view)
        applyTransformA()
    }

    fun detachTextureViewA(view: TextureView?) {
        if (view == null || textureViewA !== view) return
        layoutListenerA?.let { view.removeOnLayoutChangeListener(it) }
        layoutListenerA = null
        videoPlayerA?.clearVideoTextureView(view)
        textureViewA = null
        lastTransformKeyA = null
    }

    fun attachTextureViewB(view: TextureView) {
        if (textureViewB === view) return
        detachTextureViewB(textureViewB)
        textureViewB = view
        lastTransformKeyB = null
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyTransformB()
        }
        layoutListenerB = listener
        view.addOnLayoutChangeListener(listener)
        videoPlayerB?.setVideoTextureView(view)
        applyTransformB()
    }

    fun detachTextureViewB(view: TextureView?) {
        if (view == null || textureViewB !== view) return
        layoutListenerB?.let { view.removeOnLayoutChangeListener(it) }
        layoutListenerB = null
        videoPlayerB?.clearVideoTextureView(view)
        textureViewB = null
        lastTransformKeyB = null
    }

    /**
     * Synchronizes preview video players to the active timeline slot and integer frame.
     */
    fun syncToFrame(
        project: ProjectState?,
        slot: TimelineSlot?,
        currentFrame: Long,
        fps: Int,
        isPlaying: Boolean,
        isScrubbing: Boolean = false,
    ) {
        lastSyncProject = project
        lastSyncSlot = slot
        lastSyncFrame = currentFrame
        lastSyncFps = fps

        val safeFps = fps.coerceAtLeast(1)
        if (project == null || slot == null) {
            clearVideoSlotA()
            clearVideoSlotB()
            _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.NONE) }
            lastSyncedSlotId = null
            lastSyncedSlotKind = null
            return
        }

        val slotChanged = lastSyncedSlotId != slot.id
        val kindChanged = lastSyncedSlotKind != slot.kind
        val playStateChanged = lastWasPlaying != isPlaying
        val scrubChanged = isScrubbing != isScrubbingMode
        val scrubJustEnded = isScrubbingMode && !isScrubbing
        lastSyncedSlotId = slot.id
        lastSyncedSlotKind = slot.kind
        lastWasPlaying = isPlaying
        isScrubbingMode = isScrubbing

        val slotOffsetFrames = (currentFrame - slot.startFrame).coerceAtLeast(0L)
        val slotOffsetMs = (slotOffsetFrames * 1_000L) / safeFps
        val nowMs = SystemClock.elapsedRealtime()
        val seekParams = if (isScrubbing) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT

        when (val kind = slot.kind) {
            is SlotKind.BoxSplit -> {
                val box = project.boxes.firstOrNull { it.id == kind.boxId }
                if (box == null) {
                    clearVideoSlotA()
                    clearVideoSlotB()
                    _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.NONE) }
                    return
                }
                activeWinnerOnB = false
                activeBoxCropYA = box.clipACropY
                activeBoxCropYB = box.clipBCropY

                val speedA = box.clipASpeed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f
                val speedB = box.clipBSpeed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f
                val slipAMs = (box.clipASlipFrame.coerceAtLeast(0L) * 1_000L) / safeFps
                val slipBMs = (box.clipBSlipFrame.coerceAtLeast(0L) * 1_000L) / safeFps
                val targetAMs = loopOrClampMs(
                    slipAMs + (slotOffsetMs * speedA).roundToLong(),
                    box.clipA.durationUs,
                )
                val targetBMs = loopOrClampMs(
                    slipBMs + (slotOffsetMs * speedB).roundToLong(),
                    box.clipB.durationUs,
                )

                val pA = ensureVideoPlayerA()
                val pB = ensureVideoPlayerB()
                if (scrubChanged || scrubJustEnded) {
                    pA.setSeekParameters(seekParams)
                    pB.setSeekParameters(seekParams)
                }
                if (abs(currentSpeedA - speedA) > 0.005f) {
                    currentSpeedA = speedA
                    pA.setPlaybackSpeed(speedA)
                }
                if (abs(currentSpeedB - speedB) > 0.005f) {
                    currentSpeedB = speedB
                    pB.setPlaybackSpeed(speedB)
                }

                val uriAChanged = prepareVideoPlayer(pA, box.clipA.uri, targetAMs, isSlotA = true)
                val uriBChanged = prepareVideoPlayer(pB, box.clipB.uri, targetBMs, isSlotA = false)

                val allowScrubSeek = !isScrubbing || (nowMs - lastScrubSeekMs >= 45L)
                val forceCutSeek = slotChanged || kindChanged || playStateChanged || scrubJustEnded

                var didSeek = false
                if (!uriAChanged && shouldSeekPlayer(pA, targetAMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs)) {
                    pA.seekTo(targetAMs)
                    didSeek = true
                }
                if (!uriBChanged && shouldSeekPlayer(pB, targetBMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs)) {
                    pB.seekTo(targetBMs)
                    didSeek = true
                }
                if (didSeek) {
                    if (isScrubbing) lastScrubSeekMs = nowMs
                    if (isPlaying && !forceCutSeek) lastPlaybackResyncMs = nowMs
                }

                val shouldPlay = isPlaying && !isScrubbing
                if (pA.playWhenReady != shouldPlay) pA.playWhenReady = shouldPlay
                if (pB.playWhenReady != shouldPlay) pB.playWhenReady = shouldPlay

                if (_renderState.value.paneMode != ActivePreviewPaneMode.BOX_SPLIT) {
                    _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.BOX_SPLIT) }
                }
                applyTransformA()
                applyTransformB()
            }

            is SlotKind.Winner -> {
                val clip = resolveWinnerClip(project, kind)
                if (clip == null) {
                    clearVideoSlotA()
                    _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.NONE) }
                    return
                }

                // Zero-stutter optimization: if Winner is Side B (non-overridden) and playerB already
                // holds this exact clip from the preceding BoxSplit, render playerB full-frame without
                // unloading or re-preparing playerA!
                val reuseWarmB = kind.overrideClip == null &&
                    kind.side == BoxSide.B &&
                    videoPlayerB != null &&
                    currentVideoUriB == clip.uri &&
                    videoPlayerB?.playbackState != Player.STATE_IDLE

                activeWinnerOnB = reuseWarmB
                activeWinnerCrop = kind.crop
                val speed = kind.speed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f
                val slipMs = (kind.slipFrame.coerceAtLeast(0L) * 1_000L) / safeFps
                val targetMs = loopOrClampMs(
                    slipMs + (slotOffsetMs * speed).roundToLong(),
                    clip.durationUs,
                )

                val allowScrubSeek = !isScrubbing || (nowMs - lastScrubSeekMs >= 45L)
                val forceCutSeek = slotChanged || kindChanged || playStateChanged || scrubJustEnded
                val shouldPlay = isPlaying && !isScrubbing

                if (reuseWarmB) {
                    activeBoxCropYB = null
                    // Pause playerA warm (do NOT clearMediaItems) so next BoxSplit cut is instant.
                    videoPlayerA?.let { if (it.playWhenReady) it.playWhenReady = false }

                    val pB = ensureVideoPlayerB()
                    if (scrubChanged || scrubJustEnded) pB.setSeekParameters(seekParams)
                    if (abs(currentSpeedB - speed) > 0.005f) {
                        currentSpeedB = speed
                        pB.setPlaybackSpeed(speed)
                    }
                    if (shouldSeekPlayer(pB, targetMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs)) {
                        pB.seekTo(targetMs)
                        if (isScrubbing) lastScrubSeekMs = nowMs
                        if (isPlaying && !forceCutSeek) lastPlaybackResyncMs = nowMs
                    }
                    if (pB.playWhenReady != shouldPlay) pB.playWhenReady = shouldPlay

                    if (_renderState.value.paneMode != ActivePreviewPaneMode.WINNER_ON_B) {
                        _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.WINNER_ON_B) }
                    }
                    applyTransformB()
                } else {
                    activeBoxCropYA = null
                    // Pause playerB warm (do NOT clearMediaItems) so next BoxSplit cut is instant.
                    videoPlayerB?.let { if (it.playWhenReady) it.playWhenReady = false }

                    val pA = ensureVideoPlayerA()
                    if (scrubChanged || scrubJustEnded) pA.setSeekParameters(seekParams)
                    if (abs(currentSpeedA - speed) > 0.005f) {
                        currentSpeedA = speed
                        pA.setPlaybackSpeed(speed)
                    }
                    val uriAChanged = prepareVideoPlayer(pA, clip.uri, targetMs, isSlotA = true)
                    if (!uriAChanged && shouldSeekPlayer(pA, targetMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs)) {
                        pA.seekTo(targetMs)
                        if (isScrubbing) lastScrubSeekMs = nowMs
                        if (isPlaying && !forceCutSeek) lastPlaybackResyncMs = nowMs
                    }
                    if (pA.playWhenReady != shouldPlay) pA.playWhenReady = shouldPlay

                    if (_renderState.value.paneMode != ActivePreviewPaneMode.WINNER_ON_A) {
                        _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.WINNER_ON_A) }
                    }
                    applyTransformA()
                }
            }
        }
    }

    /**
     * Updates Winner crop/pan matrix live at 60Hz during 1-finger pan or 2-finger pinch.
     */
    fun updateWinnerCropLive(crop: CropTransform) {
        activeWinnerCrop = crop
        if (activeWinnerOnB) {
            applyTransformB()
        } else {
            applyTransformA()
        }
    }

    /**
     * Updates BoxSplit vertical framing (`cropY in [-0.5, 0.5]`) live at 60Hz during direct drag.
     */
    fun updateBoxCropYLive(side: BoxSide, cropY: Float) {
        val safeCropY = cropY.coerceIn(-0.5f, 0.5f)
        if (side == BoxSide.A) {
            activeBoxCropYA = safeCropY
            applyTransformA()
        } else {
            activeBoxCropYB = safeCropY
            applyTransformB()
        }
    }

    /**
     * Returns exact zero-black-border `(maxPanX, maxPanY)` bounds for the currently visible Winner
     * video so 1-finger drag stops smoothly at the frame edge even at `scale == 1.0`.
     */
    fun currentWinnerPanBounds(scale: Float): Pair<Float, Float> {
        val view = if (activeWinnerOnB) textureViewB else textureViewA
        val videoSize = if (activeWinnerOnB) videoSizeB else videoSizeA
        val viewW = view?.width?.toFloat() ?: 0f
        val viewH = view?.height?.toFloat() ?: 0f
        val videoW = videoSize.width
        val videoH = videoSize.height
        if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) {
            val fallback = ((scale.coerceIn(1f, 4f) - 1f) * 0.5f).coerceAtLeast(0f)
            return fallback to fallback
        }
        val viewAspect = viewW / viewH
        val pixelRatio = videoSize.pixelWidthHeightRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
        val videoAspect = (videoW.toFloat() * pixelRatio) / videoH.toFloat()
        val framing = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = videoAspect,
            canvasAspect = viewAspect,
            crop = CropTransform(scale = scale, tx = 0f, ty = 0f),
        )
        return framing.maxPanX to framing.maxPanY
    }

    fun prepareAudio(uriString: String, positionMs: Long = 0L) {
        val player = ensureAudioPlayer()
        val safePos = positionMs.coerceAtLeast(0L)
        if (currentAudioUri != uriString) {
            currentAudioUri = uriString
            player.setMediaItem(MediaItem.fromUri(Uri.parse(uriString)), safePos)
            player.prepare()
        } else if (abs(player.currentPosition - safePos) > 25L) {
            player.seekTo(safePos)
        }
    }

    fun setAudioPlaying(play: Boolean) {
        audioPlayer?.playWhenReady = play
        if (!play) {
            videoPlayerA?.playWhenReady = false
            videoPlayerB?.playWhenReady = false
        }
    }

    fun seekAudioMs(positionMs: Long) {
        val player = audioPlayer ?: return
        val safePos = positionMs.coerceAtLeast(0L)
        if (abs(player.currentPosition - safePos) > 20L) {
            player.seekTo(safePos)
        }
    }

    fun currentAudioPositionMs(): Long = audioPlayer?.currentPosition ?: 0L

    fun isAudioEnded(): Boolean = audioPlayer?.playbackState == Player.STATE_ENDED

    override fun onStart(owner: LifecycleOwner) {
        val proj = lastSyncProject
        val slot = lastSyncSlot
        if (proj != null && slot != null && videoPlayerA == null) {
            syncToFrame(
                project = proj,
                slot = slot,
                currentFrame = lastSyncFrame,
                fps = lastSyncFps,
                isPlaying = false,
                isScrubbing = false,
            )
        }
    }

    override fun onPause(owner: LifecycleOwner) {
        audioPlayer?.pause()
        videoPlayerA?.pause()
        videoPlayerB?.pause()
        onLifecyclePaused()
    }

    override fun onStop(owner: LifecycleOwner) {
        releasePlayersOnly()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        release()
    }

    fun release() {
        releasePlayersOnly()
        detachTextureViewA(textureViewA)
        detachTextureViewB(textureViewB)
    }

    private fun releasePlayersOnly() {
        videoPlayerA?.let { p ->
            textureViewA?.let { p.clearVideoTextureView(it) }
            p.release()
        }
        videoPlayerA = null
        currentVideoUriA = null
        videoSizeA = VideoSize.UNKNOWN
        currentSpeedA = 1f
        lastTransformKeyA = null

        videoPlayerB?.let { p ->
            textureViewB?.let { p.clearVideoTextureView(it) }
            p.release()
        }
        videoPlayerB = null
        currentVideoUriB = null
        videoSizeB = VideoSize.UNKNOWN
        currentSpeedB = 1f
        lastTransformKeyB = null

        audioPlayer?.release()
        audioPlayer = null
        currentAudioUri = null

        lastSyncedSlotId = null
        lastSyncedSlotKind = null
        lastWasPlaying = false
        _renderState.value = PreviewRenderState()
    }

    private fun clearVideoSlotA() {
        videoPlayerA?.let {
            it.pause()
            it.clearMediaItems()
        }
        currentVideoUriA = null
        videoSizeA = VideoSize.UNKNOWN
        lastTransformKeyA = null
        _renderState.update { it.copy(isSlotAReady = false) }
    }

    private fun clearVideoSlotB() {
        videoPlayerB?.let {
            it.pause()
            it.clearMediaItems()
        }
        currentVideoUriB = null
        videoSizeB = VideoSize.UNKNOWN
        lastTransformKeyB = null
        _renderState.update { it.copy(isSlotBReady = false) }
    }

    private fun prepareVideoPlayer(
        player: ExoPlayer,
        uriString: String,
        initialPositionMs: Long,
        isSlotA: Boolean,
    ): Boolean {
        val currentUri = if (isSlotA) currentVideoUriA else currentVideoUriB
        if (currentUri == uriString && player.playbackState != Player.STATE_IDLE) {
            return false
        }
        if (isSlotA) {
            currentVideoUriA = uriString
            lastTransformKeyA = null
        } else {
            currentVideoUriB = uriString
            lastTransformKeyB = null
        }
        player.setMediaItem(MediaItem.fromUri(Uri.parse(uriString)), initialPositionMs.coerceAtLeast(0L))
        player.prepare()
        return true
    }

    private fun shouldSeekPlayer(
        player: ExoPlayer,
        targetMs: Long,
        isPlaying: Boolean,
        isScrubbing: Boolean,
        allowScrubSeek: Boolean,
        forceCutSeek: Boolean,
        nowMs: Long,
    ): Boolean {
        val driftMs = abs(player.currentPosition - targetMs)
        return when {
            isScrubbing -> allowScrubSeek && driftMs > 24L
            !isPlaying -> forceCutSeek && driftMs > 12L || driftMs > 16L
            forceCutSeek -> driftMs > 32L
            else -> driftMs > 260L && (nowMs - lastPlaybackResyncMs >= 450L)
        }
    }

    private fun buildLeanVideoPlayer(): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 1_500,
                /* maxBufferMs = */ 5_000,
                /* bufferForPlaybackMs = */ 100,
                /* bufferForPlaybackAfterRebufferMs = */ 200,
            )
            .build()
        val renderersFactory = DefaultRenderersFactory(context.applicationContext)
            .setEnableDecoderFallback(true)
        return ExoPlayer.Builder(context.applicationContext, renderersFactory)
            .setLoadControl(loadControl)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
                setSeekParameters(SeekParameters.EXACT)
            }
    }

    private fun ensureVideoPlayerA(): ExoPlayer {
        videoPlayerA?.let { return it }
        return buildLeanVideoPlayer().apply {
            addListener(
                object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        videoSizeA = videoSize
                        lastTransformKeyA = null
                        applyTransformA()
                    }

                    override fun onRenderedFirstFrame() {
                        _renderState.update { it.copy(isSlotAReady = true) }
                    }
                }
            )
            textureViewA?.let { setVideoTextureView(it) }
            videoPlayerA = this
        }
    }

    private fun ensureVideoPlayerB(): ExoPlayer {
        videoPlayerB?.let { return it }
        return buildLeanVideoPlayer().apply {
            addListener(
                object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        videoSizeB = videoSize
                        lastTransformKeyB = null
                        applyTransformB()
                    }

                    override fun onRenderedFirstFrame() {
                        _renderState.update { it.copy(isSlotBReady = true) }
                    }
                }
            )
            textureViewB?.let { setVideoTextureView(it) }
            videoPlayerB = this
        }
    }

    private fun ensureAudioPlayer(): ExoPlayer {
        audioPlayer?.let { return it }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1_500, 6_000, 100, 200)
            .build()
        return ExoPlayer.Builder(context.applicationContext)
            .setLoadControl(loadControl)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
                audioPlayer = this
            }
    }

    private fun applyTransformA() {
        val view = textureViewA ?: return
        val boxCropY = activeBoxCropYA
        val isBoxMode = boxCropY != null
        val key = buildTransformKey(view, videoSizeA, isBoxMode, boxCropY ?: 0f, activeWinnerCrop) ?: return
        if (key == lastTransformKeyA) return
        lastTransformKeyA = key

        if (isBoxMode) {
            applyBoxSlotVideoTransform(view, videoSizeA, boxCropY ?: 0f)
        } else {
            applySlotVideoTransform(view, videoSizeA, activeWinnerCrop)
        }
    }

    private fun applyTransformB() {
        val view = textureViewB ?: return
        val boxCropY = activeBoxCropYB
        val isBoxMode = boxCropY != null
        val key = buildTransformKey(view, videoSizeB, isBoxMode, boxCropY ?: 0f, activeWinnerCrop) ?: return
        if (key == lastTransformKeyB) return
        lastTransformKeyB = key

        if (isBoxMode) {
            applyBoxSlotVideoTransform(view, videoSizeB, boxCropY ?: 0f)
        } else {
            applySlotVideoTransform(view, videoSizeB, activeWinnerCrop)
        }
    }

    private fun buildTransformKey(
        view: TextureView,
        videoSize: VideoSize,
        isBoxMode: Boolean,
        cropY: Float,
        winnerCrop: CropTransform,
    ): TransformCacheKey? {
        if (view.width <= 0 || view.height <= 0 || videoSize.width <= 0 || videoSize.height <= 0) return null
        return TransformCacheKey(
            viewW = view.width,
            viewH = view.height,
            videoW = videoSize.width,
            videoH = videoSize.height,
            pixelRatioBits = videoSize.pixelWidthHeightRatio.toBits(),
            isBoxMode = isBoxMode,
            cropYBits = if (isBoxMode) cropY.toBits() else 0,
            scaleBits = if (isBoxMode) 0 else winnerCrop.scale.toBits(),
            txBits = if (isBoxMode) 0 else winnerCrop.tx.toBits(),
            tyBits = if (isBoxMode) 0 else winnerCrop.ty.toBits(),
        )
    }

    private fun resolveWinnerClip(project: ProjectState, winner: SlotKind.Winner): ClipRef? {
        winner.overrideClip?.let { return it }
        val box = project.boxes.firstOrNull { it.id == winner.inheritedFromBoxId } ?: return null
        return if (winner.side == BoxSide.A) box.clipA else box.clipB
    }

    private fun loopOrClampMs(positionMs: Long, clipDurationUs: Long): Long {
        val safePos = positionMs.coerceAtLeast(0L)
        val clipMs = clipDurationUs / 1_000L
        if (clipMs <= 0L) return safePos
        return safePos % clipMs
    }

    companion object {
        /**
         * Counteracts [TextureView]'s default stretch-to-fill and applies exact center-crop
         * plus [CropTransform] via [GeometryTransformMapper.computeWinnerFraming], matching
         * [WinnerCropToCanvasEffect] in [Media3VideoExporter] 1:1.
         */
        fun applySlotVideoTransform(
            textureView: TextureView,
            videoSize: VideoSize,
            crop: CropTransform,
        ) {
            val viewW = textureView.width.toFloat()
            val viewH = textureView.height.toFloat()
            val videoW = videoSize.width
            val videoH = videoSize.height
            if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) return

            val viewAspect = viewW / viewH
            val pixelRatio = videoSize.pixelWidthHeightRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
            val videoAspect = (videoW.toFloat() * pixelRatio) / videoH.toFloat()

            val framing = GeometryTransformMapper.computeWinnerFraming(
                sourceAspect = videoAspect,
                canvasAspect = viewAspect,
                crop = crop,
            )

            val matrix = Matrix().apply {
                setScale(framing.scaleX, framing.scaleY, viewW / 2f, viewH / 2f)
                postTranslate(framing.translateXFraction * viewW, framing.translateYFraction * viewH)
            }
            textureView.setTransform(matrix)
        }

        /**
         * Applies exact center-crop + vertical framing (`cropY in [-0.5, 0.5]`) inside a 50%
         * Top/Bottom Box slot, sharing [GeometryTransformMapper.computeBoxSlotFraming] 1:1 with
         * [SlotCenterCropToCanvasEffect].
         */
        fun applyBoxSlotVideoTransform(
            textureView: TextureView,
            videoSize: VideoSize,
            cropY: Float,
        ) {
            val viewW = textureView.width.toFloat()
            val viewH = textureView.height.toFloat()
            val videoW = videoSize.width
            val videoH = videoSize.height
            if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) return

            val viewAspect = viewW / viewH
            val pixelRatio = videoSize.pixelWidthHeightRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
            val videoAspect = (videoW.toFloat() * pixelRatio) / videoH.toFloat()

            val framing = GeometryTransformMapper.computeBoxSlotFraming(
                sourceAspect = videoAspect,
                slotAspect = viewAspect,
                cropY = cropY,
            )

            val matrix = Matrix().apply {
                setScale(framing.scaleX, framing.scaleY, viewW / 2f, viewH / 2f)
                postTranslate(0f, framing.translateYFraction * viewH)
            }
            textureView.setTransform(matrix)
        }
    }
}
