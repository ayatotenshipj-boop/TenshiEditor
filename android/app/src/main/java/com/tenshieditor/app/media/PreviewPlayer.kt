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

@Immutable
data class PreviewRenderState(
    val isSlotAReady: Boolean = false,
    val isSlotBReady: Boolean = false,
)

/**
 * Dual-video + audio-only lifecycle-aware Media3 preview engine (`<= 2` hardware video decoders).
 *
 * - `videoPlayerA` renders Clip A in `BoxSplit` and the active clip in `Winner` (video-only).
 * - `videoPlayerB` renders Clip B ONLY in `BoxSplit`; immediately cleared/freed in `Winner` slots.
 * - `audioPlayer` drives the master audio track when present (audio-only, 0 HW video decoders).
 * - Applies exact 1:1 center-crop + [CropTransform] matrix on [TextureView] matching [Media3VideoExporter].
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
    private var activeCropA: CropTransform = CropTransform(1f, 0f, 0f)
    private var activeBoxCropYA: Float? = null
    private var activeBoxCropYB: Float = 0f
    private var currentSpeedA: Float = 1f
    private var currentSpeedB: Float = 1f

    private var lastScrubSeekMs: Long = 0L
    private var isScrubbingMode: Boolean = false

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
    }

    fun attachTextureViewB(view: TextureView) {
        if (textureViewB === view) return
        detachTextureViewB(textureViewB)
        textureViewB = view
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
    }

    /**
     * Synchronizes preview video players to the active timeline slot and integer frame.
     * Enforces exact center-crop + pan/zoom parity with [Media3VideoExporter].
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
            return
        }

        val slotOffsetFrames = (currentFrame - slot.startFrame).coerceAtLeast(0L)
        val slotOffsetMs = (slotOffsetFrames * 1_000L) / safeFps

        val nowMs = SystemClock.elapsedRealtime()
        val scrubChanged = isScrubbing != isScrubbingMode
        isScrubbingMode = isScrubbing
        val seekParams = if (isScrubbing) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT

        when (val kind = slot.kind) {
            is SlotKind.BoxSplit -> {
                val box = project.boxes.firstOrNull { it.id == kind.boxId }
                if (box == null) {
                    clearVideoSlotA()
                    clearVideoSlotB()
                    return
                }
                activeCropA = CropTransform(1f, 0f, 0f)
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
                if (scrubChanged) {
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

                val uriAChanged = prepareVideoPlayer(pA, box.clipA.uri, isSlotA = true)
                val uriBChanged = prepareVideoPlayer(pB, box.clipB.uri, isSlotA = false)

                val allowSeek = !isScrubbing || (nowMs - lastScrubSeekMs >= 33L)
                if (uriAChanged || shouldSeekPlayer(pA, targetAMs, isPlaying, isScrubbing, allowSeek)) {
                    pA.seekTo(targetAMs)
                }
                if (uriBChanged || shouldSeekPlayer(pB, targetBMs, isPlaying, isScrubbing, allowSeek)) {
                    pB.seekTo(targetBMs)
                }
                if (isScrubbing && allowSeek) {
                    lastScrubSeekMs = nowMs
                }

                pA.playWhenReady = isPlaying && !isScrubbing
                pB.playWhenReady = isPlaying && !isScrubbing
                applyTransformA()
                applyTransformB()
            }

            is SlotKind.Winner -> {
                // Free hardware video decoder #2 immediately during full-frame Winner slots.
                clearVideoSlotB()

                val clip = resolveWinnerClip(project, kind)
                if (clip == null) {
                    clearVideoSlotA()
                    return
                }
                activeCropA = kind.crop
                activeBoxCropYA = null
                val speed = kind.speed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f
                val slipMs = (kind.slipFrame.coerceAtLeast(0L) * 1_000L) / safeFps
                val targetAMs = loopOrClampMs(
                    slipMs + (slotOffsetMs * speed).roundToLong(),
                    clip.durationUs,
                )

                val pA = ensureVideoPlayerA()
                if (scrubChanged) {
                    pA.setSeekParameters(seekParams)
                }
                if (abs(currentSpeedA - speed) > 0.005f) {
                    currentSpeedA = speed
                    pA.setPlaybackSpeed(speed)
                }

                val uriAChanged = prepareVideoPlayer(pA, clip.uri, isSlotA = true)
                val allowSeek = !isScrubbing || (nowMs - lastScrubSeekMs >= 33L)
                if (uriAChanged || shouldSeekPlayer(pA, targetAMs, isPlaying, isScrubbing, allowSeek)) {
                    pA.seekTo(targetAMs)
                    if (isScrubbing) lastScrubSeekMs = nowMs
                }

                pA.playWhenReady = isPlaying && !isScrubbing
                applyTransformA()
            }
        }
    }

    /**
     * Updates Winner crop/pan matrix live at 60Hz during pinch/pan without restarting decoding.
     */
    fun updateWinnerCropLive(crop: CropTransform) {
        activeCropA = crop
        applyTransformA()
    }

    fun prepareAudio(uriString: String, positionMs: Long = 0L) {
        val player = ensureAudioPlayer()
        if (currentAudioUri != uriString) {
            currentAudioUri = uriString
            player.setMediaItem(MediaItem.fromUri(Uri.parse(uriString)))
            player.prepare()
        }
        player.seekTo(positionMs.coerceAtLeast(0L))
    }

    fun setAudioPlaying(play: Boolean) {
        audioPlayer?.playWhenReady = play
        if (!play) {
            videoPlayerA?.playWhenReady = false
            videoPlayerB?.playWhenReady = false
        }
    }

    fun seekAudioMs(positionMs: Long) {
        audioPlayer?.seekTo(positionMs.coerceAtLeast(0L))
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

        videoPlayerB?.let { p ->
            textureViewB?.let { p.clearVideoTextureView(it) }
            p.release()
        }
        videoPlayerB = null
        currentVideoUriB = null
        videoSizeB = VideoSize.UNKNOWN
        currentSpeedB = 1f

        audioPlayer?.release()
        audioPlayer = null
        currentAudioUri = null

        _renderState.value = PreviewRenderState()
    }

    private fun clearVideoSlotA() {
        videoPlayerA?.let {
            it.pause()
            it.clearMediaItems()
        }
        currentVideoUriA = null
        videoSizeA = VideoSize.UNKNOWN
        _renderState.update { it.copy(isSlotAReady = false) }
    }

    private fun clearVideoSlotB() {
        videoPlayerB?.let {
            it.pause()
            it.clearMediaItems()
        }
        currentVideoUriB = null
        videoSizeB = VideoSize.UNKNOWN
        _renderState.update { it.copy(isSlotBReady = false) }
    }

    private fun prepareVideoPlayer(player: ExoPlayer, uriString: String, isSlotA: Boolean): Boolean {
        val currentUri = if (isSlotA) currentVideoUriA else currentVideoUriB
        if (currentUri == uriString && player.playbackState != Player.STATE_IDLE) {
            return false
        }
        if (isSlotA) {
            currentVideoUriA = uriString
            _renderState.update { it.copy(isSlotAReady = false) }
        } else {
            currentVideoUriB = uriString
            _renderState.update { it.copy(isSlotBReady = false) }
        }
        player.setMediaItem(MediaItem.fromUri(Uri.parse(uriString)))
        player.prepare()
        return true
    }

    private fun shouldSeekPlayer(
        player: ExoPlayer,
        targetMs: Long,
        isPlaying: Boolean,
        isScrubbing: Boolean,
        allowScrubSeek: Boolean,
    ): Boolean {
        val driftMs = abs(player.currentPosition - targetMs)
        return when {
            isScrubbing -> allowScrubSeek && driftMs > 16L
            !isPlaying -> driftMs > 12L
            else -> driftMs > 120L
        }
    }

    private fun ensureVideoPlayerA(): ExoPlayer {
        videoPlayerA?.let { return it }
        return ExoPlayer.Builder(context.applicationContext)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
                setSeekParameters(SeekParameters.EXACT)
                addListener(
                    object : Player.Listener {
                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            videoSizeA = videoSize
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
        return ExoPlayer.Builder(context.applicationContext)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
                setSeekParameters(SeekParameters.EXACT)
                addListener(
                    object : Player.Listener {
                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            videoSizeB = videoSize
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
        return ExoPlayer.Builder(context.applicationContext)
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
        if (boxCropY != null) {
            applyBoxSlotVideoTransform(
                textureView = view,
                videoSize = videoSizeA,
                cropY = boxCropY,
            )
        } else {
            applySlotVideoTransform(
                textureView = view,
                videoSize = videoSizeA,
                crop = activeCropA,
            )
        }
    }

    private fun applyTransformB() {
        val view = textureViewB ?: return
        applyBoxSlotVideoTransform(
            textureView = view,
            videoSize = videoSizeB,
            cropY = activeBoxCropYB,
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
         * plus [CropTransform] (scale + normalized pan), matching [Media3VideoExporter] 1:1.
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

            val cropScaleX = if (videoAspect > viewAspect) videoAspect / viewAspect else 1f
            val cropScaleY = if (videoAspect < viewAspect) viewAspect / videoAspect else 1f

            val safeScale = if (crop.scale.isFinite()) crop.scale.coerceIn(1.0f, 4.0f) else 1.0f
            val maxPan = (safeScale - 1.0f) * 0.5f
            val safeTx = if (crop.tx.isFinite()) crop.tx.coerceIn(-maxPan, maxPan) else 0f
            val safeTy = if (crop.ty.isFinite()) crop.ty.coerceIn(-maxPan, maxPan) else 0f

            val matrix = Matrix().apply {
                setScale(cropScaleX, cropScaleY, viewW / 2f, viewH / 2f)
                postScale(safeScale, safeScale, viewW / 2f, viewH / 2f)
                postTranslate(safeTx * viewW, safeTy * viewH)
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
