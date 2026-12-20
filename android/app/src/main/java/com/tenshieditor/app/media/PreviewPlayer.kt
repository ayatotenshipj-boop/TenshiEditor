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
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.tenshieditor.app.core.MediaUriValidator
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
    val cropXBits: Int,
    val cropYBits: Int,
    val boxScaleBits: Int,
    val scaleBits: Int,
    val txBits: Int,
    val tyBits: Int,
)

/**
 * Low-latency, proxy-powered dual-decoder Media3 preview engine (`<= 2` HW video decoders):
 *
 * - Consumes low-resolution 30fps / 0.5s-GOP proxies from [PreviewProxyManager] whenever ready
 *   (falling back seamlessly to the original URI only while a proxy is finishing), keeping final
 *   export 100% native via [Media3VideoExporter].
 * - Keeps `videoPlayerA` and `videoPlayerB` warm across `BoxSplit <-> Winner A / Winner B` beat cuts
 *   (zero codec tear-down, zero `prepare()` stalls, zero black-flash frames).
 * - Uses `VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF` to prevent 120Hz/60Hz display mode switch jank.
 * - Calls `textureView.invalidate()` after every `setTransform(matrix)` so paused framing drags
 *   update visually at 120Hz without delay.
 * - Shares [GeometryTransformMapper.computeBoxSlotFraming] and [GeometryTransformMapper.computeWinnerFraming]
 *   1:1 with [Media3VideoExporter].
 */
@OptIn(UnstableApi::class)
class PreviewPlayer(
    private val context: Context,
    private val onLifecyclePaused: () -> Unit = {},
    private val onProxyFailed: (String) -> Unit = {},
) : DefaultLifecycleObserver {

    private val allowedMediaRoots: List<java.io.File> by lazy {
        listOf(context.applicationContext.cacheDir, java.io.File(context.applicationContext.filesDir, "projects"))
    }

    private var videoPlayerA: ExoPlayer? = null
    private var videoPlayerB: ExoPlayer? = null
    private var audioPlayer: ExoPlayer? = null

    private var textureViewA: TextureView? = null
    private var textureViewB: TextureView? = null
    private var layoutListenerA: View.OnLayoutChangeListener? = null
    private var layoutListenerB: View.OnLayoutChangeListener? = null

    private var proxyUris: Map<String, String> = emptyMap()
    private val brokenProxyUris = HashSet<String>()
    private var pendingProxyUpgrade: Boolean = false

    private var currentVideoUriA: String? = null
    private var originalVideoUriA: String? = null
    private var renderedVideoUriA: String? = null
    private var currentVideoUriB: String? = null
    private var originalVideoUriB: String? = null
    private var renderedVideoUriB: String? = null
    private var currentAudioUri: String? = null

    private var videoSizeA: VideoSize = VideoSize.UNKNOWN
    private var videoSizeB: VideoSize = VideoSize.UNKNOWN

    private var activeWinnerCrop: CropTransform = CropTransform(1f, 0f, 0f)
    private var activeBoxCropXA: Float? = null
    private var activeBoxCropYA: Float? = null
    private var activeBoxScaleA: Float = 1f
    private var activeBoxCropXB: Float? = null
    private var activeBoxCropYB: Float? = null
    private var activeBoxScaleB: Float = 1f
    private var activeWinnerOnB: Boolean = false
    private var isLiveFramingDrag: Boolean = false

    private var currentSpeedA: Float = 1f
    private var currentSpeedB: Float = 1f
    private var currentSeekParamsA: SeekParameters = SeekParameters.CLOSEST_SYNC
    private var currentSeekParamsB: SeekParameters = SeekParameters.CLOSEST_SYNC

    private var lastTransformKeyA: TransformCacheKey? = null
    private var lastTransformKeyB: TransformCacheKey? = null

    private var lastScrubSeekMs: Long = 0L
    private var lastPlaybackResyncMsA: Long = 0L
    private var lastPlaybackResyncMsB: Long = 0L
    private var isScrubbingMode: Boolean = false
    private var lastSyncedSlotId: String? = null
    private var lastSyncedSlotKind: SlotKind? = null
    private var lastSyncedAudioSegmentId: String? = null
    private var lastAudioResyncMs: Long = 0L
    private var lastWasPlaying: Boolean = false

    private var lastSyncProject: ProjectState? = null
    private var lastSyncSlot: TimelineSlot? = null
    private var lastSyncFrame: Long = 0L
    private var lastSyncFps: Int = 60
    private var suspendedForExport: Boolean = false

    private val _renderState = MutableStateFlow(PreviewRenderState())
    val renderState: StateFlow<PreviewRenderState> = _renderState.asStateFlow()

    /**
     * Updates the `originalUri -> lowResProxyFileUri` map. If any currently loaded player can
     * now switch from a heavy native clip to its finished low-res proxy, re-syncs seamlessly.
     */
    fun updateProxyMap(map: Map<String, String>) {
        if (proxyUris == map) return
        val oldMap = proxyUris
        proxyUris = map
        val proj = lastSyncProject ?: return
        val slot = lastSyncSlot ?: return
        // Only trigger hot-swap if one of the active slot's URIs actually gained/changed a proxy.
        val activeOriginals = when (val k = slot.kind) {
            is SlotKind.BoxSplit -> proj.boxes.firstOrNull { it.id == k.boxId }
                ?.let { listOf(it.clipA.uri, it.clipB.uri) }.orEmpty()
            is SlotKind.Winner -> listOfNotNull(resolveWinnerClip(proj, k)?.uri)
            is SlotKind.Clip -> listOf(k.clip.uri)
        }
        val upgraded = activeOriginals.any { oldMap[it] != map[it] }
        if (upgraded) {
            if (lastWasPlaying) {
                // Defer proxy hot-swap until playback pauses or cuts to avoid mid-playback stutter.
                pendingProxyUpgrade = true
            } else {
                pendingProxyUpgrade = false
                syncToFrame(
                    project = proj,
                    slot = slot,
                    currentFrame = lastSyncFrame,
                    fps = lastSyncFps,
                    isPlaying = false,
                    isScrubbing = isScrubbingMode,
                )
            }
        }
    }

    fun setLiveFramingDrag(active: Boolean) {
        isLiveFramingDrag = active
    }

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
        if (suspendedForExport) return

        val safeFps = fps.coerceAtLeast(1)
        val activeSlot = slot?.takeIf { currentFrame in it.startFrame until it.endFrame }
            ?: project?.slots?.firstOrNull { currentFrame in it.startFrame until it.endFrame }
        if (project == null || activeSlot == null) {
            clearVideoSlotA()
            clearVideoSlotB()
            _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.NONE, isSlotAReady = false, isSlotBReady = false) }
            lastSyncedSlotId = null
            lastSyncedSlotKind = null
            return
        }

        val slotChanged = lastSyncedSlotId != activeSlot.id
        val kindChanged = lastSyncedSlotKind != activeSlot.kind
        val playStateChanged = lastWasPlaying != isPlaying
        val scrubJustEnded = isScrubbingMode && !isScrubbing
        if (pendingProxyUpgrade && (!isPlaying || slotChanged)) {
            pendingProxyUpgrade = false
        }
        lastSyncedSlotId = activeSlot.id
        lastSyncedSlotKind = activeSlot.kind
        lastWasPlaying = isPlaying
        isScrubbingMode = isScrubbing

        val slotOffsetFrames = (currentFrame - activeSlot.startFrame).coerceAtLeast(0L)
        val slotOffsetMs = (slotOffsetFrames * 1_000L) / safeFps
        val nowMs = SystemClock.elapsedRealtime()

        when (val kind = activeSlot.kind) {
            is SlotKind.BoxSplit -> {
                val box = project.boxes.firstOrNull { it.id == kind.boxId }
                if (box == null) {
                    clearVideoSlotA()
                    clearVideoSlotB()
                    _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.NONE) }
                    return
                }
                activeWinnerOnB = false
                if (!isLiveFramingDrag) {
                    activeBoxCropXA = box.clipACropX
                    activeBoxCropYA = box.clipACropY
                    activeBoxScaleA = box.clipAScale.takeIf { it.isFinite() }?.coerceIn(1f, 3f) ?: 1f
                    activeBoxCropXB = box.clipBCropX
                    activeBoxCropYB = box.clipBCropY
                    activeBoxScaleB = box.clipBScale.takeIf { it.isFinite() }?.coerceIn(1f, 3f) ?: 1f
                }

                val slotDurationUs = ((activeSlot.endFrame - activeSlot.startFrame).coerceAtLeast(1L) * 1_000_000L) / safeFps
                val slotOffsetUs = (slotOffsetFrames * 1_000_000L) / safeFps
                val normT = (slotOffsetUs.toDouble() / slotDurationUs.coerceAtLeast(1L).toDouble()).toFloat().coerceIn(0f, 1f)

                val baseSpeedA = (kind.clipASpeedOverride ?: box.clipASpeed)
                    .takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f
                val baseSpeedB = (kind.clipBSpeedOverride ?: box.clipBSpeed)
                    .takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f
                val rampA = if (kind.clipASpeedOverride != null) null else box.clipASpeedRamp
                val rampB = if (kind.clipBSpeedOverride != null) null else box.clipBSpeedRamp
                val speedA = SpeedRampMath.evaluate(rampA, baseSpeedA, normT)
                val speedB = SpeedRampMath.evaluate(rampB, baseSpeedB, normT)
                val slipAMs = ((kind.clipASlipOverride ?: box.clipASlipFrame).coerceAtLeast(0L) * 1_000L) / safeFps
                val slipBMs = ((kind.clipBSlipOverride ?: box.clipBSlipFrame).coerceAtLeast(0L) * 1_000L) / safeFps
                val offsetAMs = SpeedRampMath.computeSourceOffsetUs(rampA, baseSpeedA, slotDurationUs, slotOffsetUs) / 1_000L
                val offsetBMs = SpeedRampMath.computeSourceOffsetUs(rampB, baseSpeedB, slotDurationUs, slotOffsetUs) / 1_000L
                val targetAMs = loopOrClampMs(
                    slipAMs + offsetAMs,
                    box.clipA.durationUs,
                )
                val targetBMs = loopOrClampMs(
                    slipBMs + offsetBMs,
                    box.clipB.durationUs,
                )

                val playUriA = resolvePlaybackUri(box.clipA.uri)
                val playUriB = resolvePlaybackUri(box.clipB.uri)
                val seekParamsA = chooseSeekParameters(isScrubbing, isPlaying, isProxy = playUriA != box.clipA.uri)
                val seekParamsB = chooseSeekParameters(isScrubbing, isPlaying, isProxy = playUriB != box.clipB.uri)

                val pA = ensureVideoPlayerA()
                val pB = ensureVideoPlayerB()
                applySeekParamsA(pA, seekParamsA)
                applySeekParamsB(pB, seekParamsB)

                if (abs(currentSpeedA - speedA) > 0.005f) {
                    currentSpeedA = speedA
                    pA.setPlaybackSpeed(speedA)
                }
                if (abs(currentSpeedB - speedB) > 0.005f) {
                    currentSpeedB = speedB
                    pB.setPlaybackSpeed(speedB)
                }

                val uriAChanged = prepareVideoPlayer(
                    player = pA,
                    uriString = playUriA,
                    originalUri = box.clipA.uri,
                    initialPositionMs = targetAMs,
                    isSlotA = true,
                )
                val uriBChanged = prepareVideoPlayer(
                    player = pB,
                    uriString = playUriB,
                    originalUri = box.clipB.uri,
                    initialPositionMs = targetBMs,
                    isSlotA = false,
                )

                val allowScrubSeek = !isScrubbing || (nowMs - lastScrubSeekMs >= 32L)
                val forceCutSeek = slotChanged || kindChanged || playStateChanged || scrubJustEnded

                var didScrubSeek = false
                if (!uriAChanged && shouldSeekPlayer(pA, targetAMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs, lastPlaybackResyncMsA)) {
                    pA.seekTo(targetAMs)
                    didScrubSeek = true
                    if (isPlaying && !forceCutSeek) lastPlaybackResyncMsA = nowMs
                }
                if (!uriBChanged && shouldSeekPlayer(pB, targetBMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs, lastPlaybackResyncMsB)) {
                    pB.seekTo(targetBMs)
                    didScrubSeek = true
                    if (isPlaying && !forceCutSeek) lastPlaybackResyncMsB = nowMs
                }
                if (didScrubSeek && isScrubbing) {
                    lastScrubSeekMs = nowMs
                }

                val shouldPlay = isPlaying && !isScrubbing
                val volA = if (box.clipAMuted) 0f else box.clipAVolume.coerceIn(0f, 1f)
                val volB = if (box.clipBMuted) 0f else box.clipBVolume.coerceIn(0f, 1f)
                if (abs(pA.volume - volA) > 0.01f) pA.volume = volA
                if (abs(pB.volume - volB) > 0.01f) pB.volume = volB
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
                    clearVideoSlotB()
                    _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.NONE) }
                    return
                }

                val playUri = resolvePlaybackUri(clip.uri)
                val isProxy = playUri != clip.uri
                val seekParams = chooseSeekParameters(isScrubbing, isPlaying, isProxy = isProxy)

                // Zero-stutter optimization: if Winner is Side B (non-overridden) and playerB already
                // holds this exact clip (or proxy) from the preceding BoxSplit, promote playerB full-frame!
                val reuseWarmB = kind.overrideClip == null &&
                    kind.side == BoxSide.B &&
                    videoPlayerB != null &&
                    currentVideoUriB == playUri &&
                    videoPlayerB?.playbackState != Player.STATE_IDLE

                activeWinnerOnB = reuseWarmB
                if (!isLiveFramingDrag) {
                    activeWinnerCrop = kind.crop
                }
                val slotDurationUs = ((activeSlot.endFrame - activeSlot.startFrame).coerceAtLeast(1L) * 1_000_000L) / safeFps
                val slotOffsetUs = (slotOffsetFrames * 1_000_000L) / safeFps
                val normT = (slotOffsetUs.toDouble() / slotDurationUs.coerceAtLeast(1L).toDouble()).toFloat().coerceIn(0f, 1f)
                val baseSpeed = kind.speed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f
                val speed = SpeedRampMath.evaluate(kind.speedRamp, baseSpeed, normT)
                val slipMs = (kind.slipFrame.coerceAtLeast(0L) * 1_000L) / safeFps
                val targetMs = loopOrClampMs(
                    slipMs + SpeedRampMath.computeSourceOffsetUs(kind.speedRamp, baseSpeed, slotDurationUs, slotOffsetUs) / 1_000L,
                    clip.durationUs,
                )

                val allowScrubSeek = !isScrubbing || (nowMs - lastScrubSeekMs >= 32L)
                val forceCutSeek = slotChanged || kindChanged || playStateChanged || scrubJustEnded
                val shouldPlay = isPlaying && !isScrubbing

                val winnerVol = if (kind.muted) 0f else kind.volume.coerceIn(0f, 1f)
                if (reuseWarmB) {
                    activeBoxCropXB = null
                    activeBoxCropYB = null
                    videoPlayerA?.let {
                        if (it.playWhenReady) it.playWhenReady = false
                        if (it.volume != 0f) it.volume = 0f
                    }

                    val pB = ensureVideoPlayerB()
                    if (abs(pB.volume - winnerVol) > 0.01f) pB.volume = winnerVol
                    applySeekParamsB(pB, seekParams)
                    if (abs(currentSpeedB - speed) > 0.005f) {
                        currentSpeedB = speed
                        pB.setPlaybackSpeed(speed)
                    }
                    if (shouldSeekPlayer(pB, targetMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs, lastPlaybackResyncMsB)) {
                        pB.seekTo(targetMs)
                        if (isScrubbing) lastScrubSeekMs = nowMs
                        if (isPlaying && !forceCutSeek) lastPlaybackResyncMsB = nowMs
                    }
                    if (pB.playWhenReady != shouldPlay) pB.playWhenReady = shouldPlay

                    if (_renderState.value.paneMode != ActivePreviewPaneMode.WINNER_ON_B) {
                        _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.WINNER_ON_B) }
                    }
                    applyTransformB()
                } else {
                    activeBoxCropXA = null
                    activeBoxCropYA = null
                    videoPlayerB?.let {
                        if (it.playWhenReady) it.playWhenReady = false
                        if (it.volume != 0f) it.volume = 0f
                    }

                    val pA = ensureVideoPlayerA()
                    if (abs(pA.volume - winnerVol) > 0.01f) pA.volume = winnerVol
                    applySeekParamsA(pA, seekParams)
                    if (abs(currentSpeedA - speed) > 0.005f) {
                        currentSpeedA = speed
                        pA.setPlaybackSpeed(speed)
                    }
                    val uriAChanged = prepareVideoPlayer(
                        player = pA,
                        uriString = playUri,
                        originalUri = clip.uri,
                        initialPositionMs = targetMs,
                        isSlotA = true,
                    )
                    if (!uriAChanged && shouldSeekPlayer(pA, targetMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs, lastPlaybackResyncMsA)) {
                        pA.seekTo(targetMs)
                        if (isScrubbing) lastScrubSeekMs = nowMs
                        if (isPlaying && !forceCutSeek) lastPlaybackResyncMsA = nowMs
                    }
                    if (pA.playWhenReady != shouldPlay) pA.playWhenReady = shouldPlay

                    if (_renderState.value.paneMode != ActivePreviewPaneMode.WINNER_ON_A) {
                        _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.WINNER_ON_A) }
                    }
                    applyTransformA()
                }
            }

            is SlotKind.Clip -> {
                val clip = kind.clip
                if (clip.uri.isBlank()) {
                    clearVideoSlotA()
                    clearVideoSlotB()
                    _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.NONE) }
                    return
                }
                activeWinnerOnB = false
                activeBoxCropXA = null
                activeBoxCropYA = null
                videoPlayerB?.let { if (it.playWhenReady) it.playWhenReady = false }
                if (!isLiveFramingDrag) {
                    activeWinnerCrop = kind.crop
                }

                val playUri = resolvePlaybackUri(clip.uri)
                val isProxy = playUri != clip.uri
                val seekParams = chooseSeekParameters(isScrubbing, isPlaying, isProxy = isProxy)
                val slotDurationUs = ((activeSlot.endFrame - activeSlot.startFrame).coerceAtLeast(1L) * 1_000_000L) / safeFps
                val slotOffsetUs = (slotOffsetFrames * 1_000_000L) / safeFps
                val normT = (slotOffsetUs.toDouble() / slotDurationUs.coerceAtLeast(1L).toDouble()).toFloat().coerceIn(0f, 1f)
                val baseSpeed = kind.speed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f
                val speed = SpeedRampMath.evaluate(kind.speedRamp, baseSpeed, normT)
                val slipMs = (kind.slipFrame.coerceAtLeast(0L) * 1_000L) / safeFps
                val targetMs = loopOrClampMs(
                    slipMs + SpeedRampMath.computeSourceOffsetUs(kind.speedRamp, baseSpeed, slotDurationUs, slotOffsetUs) / 1_000L,
                    clip.durationUs,
                )
                val allowScrubSeek = !isScrubbing || (nowMs - lastScrubSeekMs >= 32L)
                val forceCutSeek = slotChanged || kindChanged || playStateChanged || scrubJustEnded
                val shouldPlay = isPlaying && !isScrubbing

                val pA = ensureVideoPlayerA()
                videoPlayerB?.let { if (it.volume != 0f) it.volume = 0f }
                val clipVol = if (kind.muted) 0f else kind.volume.coerceIn(0f, 1f)
                if (abs(pA.volume - clipVol) > 0.01f) pA.volume = clipVol
                applySeekParamsA(pA, seekParams)
                if (abs(currentSpeedA - speed) > 0.005f) {
                    currentSpeedA = speed
                    pA.setPlaybackSpeed(speed)
                }
                val uriAChanged = prepareVideoPlayer(
                    player = pA,
                    uriString = playUri,
                    originalUri = clip.uri,
                    initialPositionMs = targetMs,
                    isSlotA = true,
                )
                if (!uriAChanged && shouldSeekPlayer(pA, targetMs, isPlaying, isScrubbing, allowScrubSeek, forceCutSeek, nowMs, lastPlaybackResyncMsA)) {
                    pA.seekTo(targetMs)
                    if (isScrubbing) lastScrubSeekMs = nowMs
                    if (isPlaying && !forceCutSeek) lastPlaybackResyncMsA = nowMs
                }
                if (pA.playWhenReady != shouldPlay) pA.playWhenReady = shouldPlay
                if (_renderState.value.paneMode != ActivePreviewPaneMode.WINNER_ON_A) {
                    _renderState.update { it.copy(paneMode = ActivePreviewPaneMode.WINNER_ON_A) }
                }
                applyTransformA()
            }
        }
    }

    /**
     * Updates Winner crop/pan matrix live at 60-120Hz during 1-finger pan or 2-finger pinch.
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
     * Updates BoxSplit X, Y & zoom scale (`cropX`, `cropY` in `[-1.5, 1.5]`, `scale` in `[1.0, 3.0]`)
     * live at 60-120Hz during direct Alight Motion-style drag/pinch with instant `TextureView.invalidate()`.
     */
    fun updateBoxCropLive(side: BoxSide, cropX: Float, cropY: Float, scale: Float? = null) {
        val safeX = cropX.coerceIn(-1.5f, 1.5f)
        val safeY = cropY.coerceIn(-1.5f, 1.5f)
        if (side == BoxSide.A) {
            activeBoxCropXA = safeX
            activeBoxCropYA = safeY
            if (scale != null && scale.isFinite()) activeBoxScaleA = scale.coerceIn(1f, 3f)
            applyTransformA()
        } else {
            activeBoxCropXB = safeX
            activeBoxCropYB = safeY
            if (scale != null && scale.isFinite()) activeBoxScaleB = scale.coerceIn(1f, 3f)
            applyTransformB()
        }
    }

    /**
     * Returns the explicit user zoom scale for the active Winner/Clip viewport (zero auto-zoom).
     */
    fun currentWinnerEffectiveScale(crop: CropTransform): Float =
        if (crop.scale.isFinite()) crop.scale.coerceIn(1f, 4f) else 1f

    /**
     * Returns Alight Motion-style free pan bounds (`±1.5 * scale`) matching Rust `clamp_crop_transform`.
     */
    fun currentWinnerPanBounds(scale: Float): Pair<Float, Float> {
        val safeScale = if (scale.isFinite()) scale.coerceIn(1f, 4f) else 1f
        val maxPan = safeScale * 1.5f
        return maxPan to maxPan
    }

    fun prepareAudio(uriString: String, positionMs: Long = 0L) {
        if (!MediaUriValidator.isAllowedUri(uriString, allowedMediaRoots)) return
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

    /**
     * Synchronizes base audio playback to the active [com.tenshieditor.core.AudioSegment] at [currentFrame].
     * Handles split cuts, ripple-deleted sections, and per-segment mute without stalling the timeline clock.
     */
    fun syncAudioToFrame(
        project: ProjectState?,
        currentFrame: Long,
        fps: Int,
        isPlaying: Boolean,
    ) {
        val audioUri = project?.audioUri?.takeIf { it.isNotBlank() }
        if (suspendedForExport || audioUri == null) {
            audioPlayer?.playWhenReady = false
            lastSyncedAudioSegmentId = null
            return
        }
        val safeFps = fps.coerceAtLeast(1)
        val segments = project.audioSegments
        val (segId, targetMs, segMuted, segVol) = if (segments.isEmpty()) {
            Quadruple(
                "legacy-0",
                (currentFrame.coerceAtLeast(0L) * 1_000L) / safeFps,
                false,
                1.0f,
            )
        } else {
            val active = segments.firstOrNull { currentFrame in it.startFrame until it.endFrame }
            if (active == null) {
                audioPlayer?.playWhenReady = false
                lastSyncedAudioSegmentId = null
                return
            }
            val offsetMs = ((currentFrame - active.startFrame).coerceAtLeast(0L) * 1_000L) / safeFps
            val srcMs = (active.sourceStartUs / 1_000L + offsetMs)
                .coerceAtMost((active.sourceEndUs / 1_000L).coerceAtLeast(0L))
            Quadruple(active.id, srcMs, active.muted, active.volume)
        }

        if (!MediaUriValidator.isAllowedUri(audioUri, allowedMediaRoots)) return
        val player = ensureAudioPlayer()
        val uriChanged = currentAudioUri != audioUri
        if (uriChanged) {
            currentAudioUri = audioUri
            player.setMediaItem(MediaItem.fromUri(Uri.parse(audioUri)), targetMs.coerceAtLeast(0L))
            player.prepare()
        }

        val effVol = if (project.audioMuted || segMuted) {
            0f
        } else {
            (project.audioVolume * segVol).coerceIn(0f, 1f)
        }
        if (abs(player.volume - effVol) > 0.01f) {
            player.volume = effVol
        }

        val segChanged = segId != lastSyncedAudioSegmentId
        lastSyncedAudioSegmentId = segId
        val nowMs = SystemClock.elapsedRealtime()
        val driftMs = abs(player.currentPosition - targetMs)
        val needSeek = !uriChanged && when {
            segChanged -> driftMs > 28L
            !isPlaying -> driftMs > 25L
            else -> driftMs > 220L && (nowMs - lastAudioResyncMs >= 350L)
        }
        if (needSeek) {
            player.seekTo(targetMs.coerceAtLeast(0L))
            if (isPlaying) lastAudioResyncMs = nowMs
        }
        val wantPlay = isPlaying && effVol > 0.001f
        if (player.playWhenReady != wantPlay) {
            player.playWhenReady = wantPlay
        }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    fun seekAudioMs(positionMs: Long) {
        val player = audioPlayer ?: return
        val safePos = positionMs.coerceAtLeast(0L)
        if (abs(player.currentPosition - safePos) > 20L) {
            player.seekTo(safePos)
        }
    }

    fun currentAudioPositionMs(): Long = audioPlayer?.currentPosition ?: 0L

    fun isAudioEnded(): Boolean = audioPlayer?.playbackState == Player.STATE_ENDED

    fun suspendForExport() {
        if (suspendedForExport) return
        suspendedForExport = true
        releasePlayersOnly()
    }

    fun resumeAfterExport() {
        if (!suspendedForExport) return
        suspendedForExport = false
        val proj = lastSyncProject ?: return
        val slot = lastSyncSlot ?: return
        if (videoPlayerA == null) {
            syncToFrame(
                project = proj,
                slot = slot,
                currentFrame = lastSyncFrame,
                fps = lastSyncFps,
                isPlaying = false,
                isScrubbing = false,
            )
            syncAudioToFrame(
                project = proj,
                currentFrame = lastSyncFrame,
                fps = lastSyncFps,
                isPlaying = false,
            )
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        if (suspendedForExport) return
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
            syncAudioToFrame(
                project = proj,
                currentFrame = lastSyncFrame,
                fps = lastSyncFps,
                isPlaying = false,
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
        originalVideoUriA = null
        renderedVideoUriA = null
        videoSizeA = VideoSize.UNKNOWN
        currentSpeedA = 1f
        lastTransformKeyA = null

        videoPlayerB?.let { p ->
            textureViewB?.let { p.clearVideoTextureView(it) }
            p.release()
        }
        videoPlayerB = null
        currentVideoUriB = null
        originalVideoUriB = null
        renderedVideoUriB = null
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
        originalVideoUriA = null
        renderedVideoUriA = null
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
        originalVideoUriB = null
        renderedVideoUriB = null
        videoSizeB = VideoSize.UNKNOWN
        lastTransformKeyB = null
        _renderState.update { it.copy(isSlotBReady = false) }
    }

    private fun resolvePlaybackUri(originalUri: String): String {
        val candidate = proxyUris[originalUri] ?: return originalUri
        return if (brokenProxyUris.contains(candidate)) originalUri else candidate
    }

    private fun chooseSeekParameters(
        isScrubbing: Boolean,
        isPlaying: Boolean,
        isProxy: Boolean,
    ): SeekParameters = when {
        isScrubbing -> SeekParameters.CLOSEST_SYNC
        isProxy -> SeekParameters.EXACT
        isPlaying -> SeekParameters.CLOSEST_SYNC
        else -> SeekParameters.EXACT
    }

    private fun applySeekParamsA(player: ExoPlayer, params: SeekParameters) {
        if (currentSeekParamsA != params) {
            currentSeekParamsA = params
            player.setSeekParameters(params)
        }
    }

    private fun applySeekParamsB(player: ExoPlayer, params: SeekParameters) {
        if (currentSeekParamsB != params) {
            currentSeekParamsB = params
            player.setSeekParameters(params)
        }
    }

    private fun prepareVideoPlayer(
        player: ExoPlayer,
        uriString: String,
        originalUri: String,
        initialPositionMs: Long,
        isSlotA: Boolean,
    ): Boolean {
        if (!MediaUriValidator.isAllowedUri(uriString, allowedMediaRoots)) {
            return false
        }
        val currentUri = if (isSlotA) currentVideoUriA else currentVideoUriB
        val prevOriginal = if (isSlotA) originalVideoUriA else originalVideoUriB
        if (currentUri == uriString && player.playbackState != Player.STATE_IDLE) {
            return false
        }
        val switchingClip = prevOriginal != null && prevOriginal != originalUri
        if (isSlotA) {
            currentVideoUriA = uriString
            originalVideoUriA = originalUri
            if (switchingClip) {
                renderedVideoUriA = null
                _renderState.update { it.copy(isSlotAReady = false) }
            }
            lastTransformKeyA = null
        } else {
            currentVideoUriB = uriString
            originalVideoUriB = originalUri
            if (switchingClip) {
                renderedVideoUriB = null
                _renderState.update { it.copy(isSlotBReady = false) }
            }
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
        lastResyncMs: Long,
    ): Boolean {
        val driftMs = abs(player.currentPosition - targetMs)
        return when {
            isScrubbing -> allowScrubSeek && driftMs > 18L
            !isPlaying -> forceCutSeek && driftMs > 10L || driftMs > 14L
            forceCutSeek -> driftMs > 28L
            else -> driftMs > 240L && (nowMs - lastResyncMs >= 400L)
        }
    }

    private fun buildLeanVideoPlayer(): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 1_200,
                /* maxBufferMs = */ 4_000,
                /* bufferForPlaybackMs = */ 80,
                /* bufferForPlaybackAfterRebufferMs = */ 160,
            )
            .build()
        val renderersFactory = DefaultRenderersFactory(context.applicationContext)
            .setEnableDecoderFallback(true)
        return ExoPlayer.Builder(context.applicationContext, renderersFactory)
            .setLoadControl(loadControl)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                volume = 0f
                setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                setSeekParameters(SeekParameters.CLOSEST_SYNC)
            }
    }

    private fun ensureVideoPlayerA(): ExoPlayer {
        videoPlayerA?.let { return it }
        return buildLeanVideoPlayer().apply {
            currentSeekParamsA = SeekParameters.CLOSEST_SYNC
            addListener(
                object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        videoSizeA = videoSize
                        lastTransformKeyA = null
                        applyTransformA()
                    }

                    override fun onRenderedFirstFrame() {
                        renderedVideoUriA = currentVideoUriA
                        if (renderedVideoUriA != null) {
                            _renderState.update { it.copy(isSlotAReady = true) }
                        }
                        applyTransformA()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val failedUri = currentVideoUriA
                        val fallbackOriginal = originalVideoUriA
                        if (failedUri != null && fallbackOriginal != null && failedUri != fallbackOriginal &&
                            com.tenshieditor.app.core.MediaUriValidator.isAllowedUri(
                                fallbackOriginal,
                                listOf(context.cacheDir, java.io.File(context.filesDir, "projects")),
                            )
                        ) {
                            brokenProxyUris.add(failedUri)
                            onProxyFailed(failedUri)
                            val resumePos = currentPosition.coerceAtLeast(0L)
                            currentVideoUriA = fallbackOriginal
                            setMediaItem(MediaItem.fromUri(Uri.parse(fallbackOriginal)), resumePos)
                            prepare()
                        } else {
                            android.util.Log.w("PreviewPlayer", "Erro de vídeo (A): ${error.message}")
                        }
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
            currentSeekParamsB = SeekParameters.CLOSEST_SYNC
            addListener(
                object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        videoSizeB = videoSize
                        lastTransformKeyB = null
                        applyTransformB()
                    }

                    override fun onRenderedFirstFrame() {
                        renderedVideoUriB = currentVideoUriB
                        if (renderedVideoUriB != null) {
                            _renderState.update { it.copy(isSlotBReady = true) }
                        }
                        applyTransformB()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val failedUri = currentVideoUriB
                        val fallbackOriginal = originalVideoUriB
                        if (failedUri != null && fallbackOriginal != null && failedUri != fallbackOriginal &&
                            com.tenshieditor.app.core.MediaUriValidator.isAllowedUri(
                                fallbackOriginal,
                                listOf(context.cacheDir, java.io.File(context.filesDir, "projects")),
                            )
                        ) {
                            brokenProxyUris.add(failedUri)
                            onProxyFailed(failedUri)
                            val resumePos = currentPosition.coerceAtLeast(0L)
                            currentVideoUriB = fallbackOriginal
                            setMediaItem(MediaItem.fromUri(Uri.parse(fallbackOriginal)), resumePos)
                            prepare()
                        } else {
                            android.util.Log.w("PreviewPlayer", "Erro de vídeo (B): ${error.message}")
                        }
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
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        return ExoPlayer.Builder(context.applicationContext)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
                addListener(
                    object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            playWhenReady = false
                            onLifecyclePaused()
                        }
                    }
                )
                audioPlayer = this
            }
    }

    private fun applyTransformA() {
        val view = textureViewA ?: return
        val boxCropY = activeBoxCropYA
        val boxCropX = activeBoxCropXA
        val isBoxMode = boxCropY != null || boxCropX != null
        val key = buildTransformKey(
            view = view,
            videoSize = videoSizeA,
            isBoxMode = isBoxMode,
            cropX = boxCropX ?: 0f,
            cropY = boxCropY ?: 0f,
            boxScale = activeBoxScaleA,
            winnerCrop = activeWinnerCrop,
        ) ?: return
        if (key == lastTransformKeyA) return
        lastTransformKeyA = key

        if (isBoxMode) {
            applyBoxSlotVideoTransform(view, videoSizeA, boxCropX ?: 0f, boxCropY ?: 0f, activeBoxScaleA)
        } else {
            applySlotVideoTransform(view, videoSizeA, activeWinnerCrop)
        }
    }

    private fun applyTransformB() {
        val view = textureViewB ?: return
        val boxCropY = activeBoxCropYB
        val boxCropX = activeBoxCropXB
        val isBoxMode = boxCropY != null || boxCropX != null
        val key = buildTransformKey(
            view = view,
            videoSize = videoSizeB,
            isBoxMode = isBoxMode,
            cropX = boxCropX ?: 0f,
            cropY = boxCropY ?: 0f,
            boxScale = activeBoxScaleB,
            winnerCrop = activeWinnerCrop,
        ) ?: return
        if (key == lastTransformKeyB) return
        lastTransformKeyB = key

        if (isBoxMode) {
            applyBoxSlotVideoTransform(view, videoSizeB, boxCropX ?: 0f, boxCropY ?: 0f, activeBoxScaleB)
        } else {
            applySlotVideoTransform(view, videoSizeB, activeWinnerCrop)
        }
    }

    private fun buildTransformKey(
        view: TextureView,
        videoSize: VideoSize,
        isBoxMode: Boolean,
        cropX: Float,
        cropY: Float,
        boxScale: Float,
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
            cropXBits = if (isBoxMode) cropX.toBits() else 0,
            cropYBits = if (isBoxMode) cropY.toBits() else 0,
            boxScaleBits = if (isBoxMode) boxScale.toBits() else 0,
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
         *
         * Explicitly calls [TextureView.invalidate] so paused preview frames redraw instantly.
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

            val overscan = if (framing.withinNaturalCover) 1.004f else 1.0f
            val matrix = Matrix().apply {
                setScale(framing.scaleX * overscan, framing.scaleY * overscan, viewW / 2f, viewH / 2f)
                postTranslate(framing.translateXFraction * viewW, framing.translateYFraction * viewH)
            }
            textureView.setTransform(matrix)
            textureView.invalidate()
        }

        /**
         * Applies exact center-crop + X/Y framing (`cropX`, `cropY` in `[-0.5, 0.5]`) inside a 50%
         * Top/Bottom Box slot, sharing [GeometryTransformMapper.computeBoxSlotFraming] 1:1 with
         * [SlotCenterCropToCanvasEffect].
         *
         * Explicitly calls [TextureView.invalidate] so paused preview frames redraw instantly.
         */
        fun applyBoxSlotVideoTransform(
            textureView: TextureView,
            videoSize: VideoSize,
            cropX: Float = 0f,
            cropY: Float = 0f,
            scale: Float = 1f,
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
                cropX = cropX,
                cropY = cropY,
                scale = scale,
            )

            val matrix = Matrix().apply {
                setScale(framing.scaleX, framing.scaleY, viewW / 2f, viewH / 2f)
                postTranslate(
                    framing.translateXFraction * viewW,
                    framing.translateYFraction * viewH,
                )
            }
            textureView.setTransform(matrix)
            textureView.invalidate()
        }
    }
}
