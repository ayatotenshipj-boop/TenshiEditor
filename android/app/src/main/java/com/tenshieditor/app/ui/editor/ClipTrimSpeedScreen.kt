package com.tenshieditor.app.ui.editor

import android.net.Uri
import android.view.TextureView
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.tenshieditor.app.media.DeviceVideoRepository
import com.tenshieditor.app.media.PreviewPlayer
import com.tenshieditor.app.media.SpeedRampMath
import com.tenshieditor.core.SpeedRamp
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiClipA
import com.tenshieditor.app.ui.theme.TenshiClipB
import com.tenshieditor.app.ui.theme.TenshiIcons
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiOnAccent
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextPrimary
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.app.ui.theme.TenshiTextTertiary
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.CropTransform
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val SPEED_PRESETS = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)

/**
 * Fullscreen clip timing & speed adjustment screen ("Ajustar Clipe — Momento & Velocidade"):
 * - Live muted ExoPlayer preview with optional Top 50% / Bottom 50% guide + vertical face-framing drag.
 * - Draggable real-frame filmstrip with glowing `#00E5B8` selection window + `-1f` / `+1f` buttons.
 * - Speed slider (`0.25x..4.00x`) + 8 quick chips + real-time source-consumption readout.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ClipTrimSpeedScreen(
    targetTitle: String,
    clipName: String,
    clipUri: String,
    previewUri: String = clipUri,
    otherHalfUri: String? = null,
    clipDurationUs: Long,
    aspectRatio: AspectRatio,
    fps: Int,
    slotDurationFrames: Long,
    isBoxMode: Boolean,
    boxSide: BoxSide,
    initialSlipFrame: Long,
    initialSpeed: Float,
    initialSpeedRamp: SpeedRamp = SpeedRampMath.EMPTY_RAMP,
    initialScale: Float = 1f,
    initialCropX: Float = 0f,
    initialCropY: Float,
    initialWinnerCrop: CropTransform = CropTransform(1f, 0f, 0f),
    onSwitchBoxSide: ((BoxSide, currentSlip: Long, currentSpeed: Float, currentCropX: Float, currentCropY: Float, currentScale: Float, currentSpeedRamp: SpeedRamp) -> Unit)? = null,
    onBack: () -> Unit,
    onApply: (slipFrame: Long, speed: Float, cropX: Float, cropY: Float, scale: Float, speedRamp: SpeedRamp) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val safeFps = fps.coerceAtLeast(30)
    val safeClipDurUs = clipDurationUs.coerceAtLeast(500_000L)
    val clipDurSec = safeClipDurUs / 1_000_000.0
    val slotDurSec = (slotDurationFrames.coerceAtLeast(1L).toDouble() / safeFps.toDouble())
    val effectivePreviewUri = previewUri.ifBlank { clipUri }

    var slipFrame by remember(clipUri, boxSide, initialSlipFrame) { mutableLongStateOf(initialSlipFrame.coerceAtLeast(0L)) }
    var speed by remember(clipUri, boxSide, initialSpeed) { mutableFloatStateOf(initialSpeed.coerceIn(0.25f, 4.0f)) }
    var speedRamp by remember(clipUri, boxSide, initialSpeedRamp) { mutableStateOf(initialSpeedRamp) }
    var isRampTab by remember(clipUri, boxSide, initialSpeedRamp) { mutableStateOf(SpeedRampMath.isActive(initialSpeedRamp)) }
    var liveNormT by remember { mutableFloatStateOf(0f) }
    var boxScale by remember(clipUri, boxSide, initialScale) { mutableFloatStateOf(initialScale.coerceIn(1.0f, 3.0f)) }
    var cropX by remember(clipUri, boxSide, initialCropX) { mutableFloatStateOf(initialCropX.coerceIn(-1.5f, 1.5f)) }
    var cropY by remember(clipUri, boxSide, initialCropY) { mutableFloatStateOf(initialCropY.coerceIn(-1.5f, 1.5f)) }
    var isPlaying by remember { mutableStateOf(false) }

    val inPointSec = slipFrame.toDouble() / safeFps.toDouble()
    val slotDurUs = (slotDurSec * 1_000_000.0).roundToLong().coerceAtLeast(16_667L)
    val consumedSec = if (SpeedRampMath.isActive(speedRamp)) {
        SpeedRampMath.computeConsumedSourceUs(slotDurUs, speed, speedRamp) / 1_000_000.0
    } else {
        slotDurSec * speed.toDouble()
    }
    // Allow picking any starting moment inside the clip; both PreviewPlayer and VideoExporter
    // loop seamlessly if the slot lasts longer than the remaining clip tail.
    val maxSlipFrame = remember(safeClipDurUs, safeFps) {
        val clipFrames = (safeClipDurUs * safeFps) / 1_000_000L
        (clipFrames - 1L).coerceAtLeast(0L)
    }

    LaunchedEffect(maxSlipFrame) {
        if (slipFrame > maxSlipFrame) {
            slipFrame = maxSlipFrame
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    BackHandler(onBack = onBack)

    // Lean low-res proxy ExoPlayer (muted, single HW decoder) for fluid moment, speed, and X/Y framing
    val exoPlayer = remember(context) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1_200, 4_000, 80, 160)
            .build()
        val renderersFactory = DefaultRenderersFactory(context.applicationContext)
            .setEnableDecoderFallback(true)
        ExoPlayer.Builder(context.applicationContext, renderersFactory)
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
    var videoSize by remember { mutableStateOf(VideoSize.UNKNOWN) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var activeUri by remember(clipUri, effectivePreviewUri) { mutableStateOf(effectivePreviewUri) }

    fun applyPreviewMatrix() {
        val tv = textureViewRef ?: return
        if (isBoxMode) {
            PreviewPlayer.applyBoxSlotVideoTransform(tv, videoSize, cropX, cropY, boxScale)
        } else {
            PreviewPlayer.applySlotVideoTransform(tv, videoSize, initialWinnerCrop)
        }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                videoSize = size
                applyPreviewMatrix()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (activeUri != clipUri && clipUri.isNotBlank()) {
                    activeUri = clipUri
                }
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                isPlaying = false
                exoPlayer.pause()
            }
        }
        exoPlayer.addListener(listener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            exoPlayer.removeListener(listener)
            textureViewRef?.let { exoPlayer.clearVideoTextureView(it) }
            exoPlayer.release()
        }
    }

    LaunchedEffect(activeUri) {
        exoPlayer.setMediaItem(
            MediaItem.fromUri(Uri.parse(activeUri)),
            (inPointSec * 1_000.0).roundToLong().coerceAtLeast(0L),
        )
        exoPlayer.prepare()
    }

    LaunchedEffect(speed, speedRamp) {
        if (!SpeedRampMath.isActive(speedRamp)) {
            exoPlayer.setPlaybackSpeed(speed)
        }
    }

    LaunchedEffect(cropX, cropY, boxScale, videoSize, textureViewRef, initialWinnerCrop) {
        applyPreviewMatrix()
    }

    LaunchedEffect(slipFrame) {
        if (!isPlaying) {
            // Debounce rapid filmstrip drag updates so HW decoder stays silky smooth.
            delay(45L)
            exoPlayer.seekTo((inPointSec * 1_000.0).roundToLong())
        } else {
            // #31: Debounce slip seeks during playback to prevent decoder stutter.
            delay(80L)
            exoPlayer.seekTo((inPointSec * 1_000.0).roundToLong())
        }
    }

    // Loop playback cleanly inside [inPoint, inPoint + consumedSec] and follow Speed Ramp curve live.
    LaunchedEffect(isPlaying, speedRamp) {
        exoPlayer.playWhenReady = isPlaying
        if (isPlaying) {
            val initialStartMs = (inPointSec * 1_000.0).roundToLong()
            exoPlayer.seekTo(initialStartMs)
            while (isPlaying) {
                val startMs = (inPointSec * 1_000.0).roundToLong()
                val spanMs = (consumedSec * 1_000.0).roundToLong().coerceAtLeast(60L)
                val endMs = (startMs + spanMs).coerceAtMost(safeClipDurUs / 1_000L)
                val posMs = exoPlayer.currentPosition
                val norm = ((posMs - startMs).toFloat() / spanMs.toFloat()).coerceIn(0f, 1f)
                liveNormT = norm
                if (SpeedRampMath.isActive(speedRamp)) {
                    val instSpeed = SpeedRampMath.evaluate(speedRamp, speed, norm)
                    exoPlayer.setPlaybackSpeed(instSpeed)
                }
                if (endMs > startMs + 60L && posMs >= endMs) {
                    exoPlayer.seekTo(startMs)
                    liveNormT = 0f
                }
                delay(33L)
            }
        }
    }

    val filmstripFrames by produceState<List<ImageBitmap>>(initialValue = emptyList(), key1 = clipUri) {
        value = DeviceVideoRepository.extractFilmstripFrames(context, clipUri, safeClipDurUs, count = 8)
    }
    val otherHalfThumb by produceState<ImageBitmap?>(initialValue = null, key1 = otherHalfUri) {
        value = otherHalfUri?.takeIf { it.isNotBlank() }?.let {
            DeviceVideoRepository.loadThumbnailForUri(context, it, maxEdgePx = 280)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TenshiBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = TenshiBackground),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Voltar",
                        )
                    }
                },
                title = {
                    Column(horizontalAlignment = Alignment.Start, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = targetTitle,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = clipName.ifBlank { "Clipe selecionado" },
                            style = TenshiMonoStyle,
                            color = TenshiTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    Button(
                        onClick = {
                            isPlaying = false
                            val finalRamp = if (isRampTab) {
                                SpeedRampMath.sanitize(speedRamp, speed)
                            } else {
                                SpeedRampMath.EMPTY_RAMP
                            }
                            onApply(slipFrame.coerceIn(0L, maxSlipFrame), speed, cropX, cropY, boxScale, finalRamp)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TenshiAccent,
                            contentColor = TenshiOnAccent,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Text("Aplicar", style = MaterialTheme.typography.labelLarge)
                    }
                },
            )
        },
    ) { innerPadding ->
        val ratio = if (aspectRatio == AspectRatio.RATIO4X5) 0.8f else 0.75f

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val isLandscapeCompact = maxWidth > maxHeight && maxHeight < 460.dp
            val portraitPreviewHeight = (maxHeight * 0.36f).coerceIn(148.dp, 256.dp)

            val previewBlock: @Composable (Modifier) -> Unit = { blockModifier ->
                Box(
                    modifier = blockModifier
                        .background(Color(0xFF060608))
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .aspectRatio(ratio)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black)
                            .border(1.dp, TenshiBorder, RoundedCornerShape(6.dp))
                            .then(
                                if (isBoxMode) {
                                    Modifier.pointerInput(clipUri) {
                                        var startX = 0f
                                        var startY = 0f
                                        var cumDx = 0f
                                        var cumDy = 0f
                                        var axis = 0 // 0=none, 1=X, 2=Y
                                        val breakThresholdPx = 26.dp.toPx()
                                        detectDragGestures(
                                            onDragStart = {
                                                startX = cropX
                                                startY = cropY
                                                cumDx = 0f
                                                cumDy = 0f
                                                axis = 0
                                            },
                                        ) { change, dragAmount ->
                                            change.consume()
                                            cumDx += dragAmount.x
                                            cumDy += dragAmount.y
                                            if (axis == 0 && (abs(cumDx) > 4f || abs(cumDy) > 4f)) {
                                                axis = if (abs(cumDy) > abs(cumDx) * 1.45f) 2 else 1
                                            } else if (axis == 1 && abs(cumDy) > breakThresholdPx) {
                                                axis = 2
                                            }
                                            val w = size.width.coerceAtLeast(1).toFloat()
                                            val h = (size.height / 2f).coerceAtLeast(1f)
                                            if (axis == 1) {
                                                cropX = (startX + cumDx / w).coerceIn(-1.5f, 1.5f)
                                            } else if (axis == 2) {
                                                cropY = (startY + cumDy / h).coerceIn(-1.5f, 1.5f)
                                            }
                                            textureViewRef?.let { tv ->
                                                PreviewPlayer.applyBoxSlotVideoTransform(tv, videoSize, cropX, cropY, boxScale)
                                            }
                                        }
                                    }
                                } else {
                                    Modifier
                                }
                            ),
                    ) {
                        if (isBoxMode) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .clipToBounds(),
                                ) {
                                    if (boxSide == BoxSide.A) {
                                        TrimTextureView(
                                            exoPlayer = exoPlayer,
                                            onAttached = { tv ->
                                                textureViewRef = tv
                                                applyPreviewMatrix()
                                            },
                                            onDetached = { tv ->
                                                if (textureViewRef === tv) textureViewRef = null
                                            },
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color.Black),
                                        ) {
                                            if (otherHalfThumb != null) {
                                                Image(
                                                    bitmap = otherHalfThumb!!,
                                                    contentDescription = "Referência Clip A",
                                                    contentScale = ContentScale.Crop,
                                                    alpha = 0.35f,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = "CIMA",
                                        style = TenshiMonoStyle.copy(fontSize = 9.sp),
                                        color = TenshiClipA,
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(6.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color.Black.copy(alpha = 0.72f))
                                            .padding(horizontal = 5.dp, vertical = 2.dp),
                                    )
                                }
                                HorizontalDivider(thickness = 2.dp, color = TenshiAccent)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .clipToBounds(),
                                ) {
                                    if (boxSide == BoxSide.B) {
                                        TrimTextureView(
                                            exoPlayer = exoPlayer,
                                            onAttached = { tv ->
                                                textureViewRef = tv
                                                applyPreviewMatrix()
                                            },
                                            onDetached = { tv ->
                                                if (textureViewRef === tv) textureViewRef = null
                                            },
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color.Black),
                                        ) {
                                            if (otherHalfThumb != null) {
                                                Image(
                                                    bitmap = otherHalfThumb!!,
                                                    contentDescription = "Referência Clip B",
                                                    contentScale = ContentScale.Crop,
                                                    alpha = 0.35f,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = "BAIXO",
                                        style = TenshiMonoStyle.copy(fontSize = 9.sp),
                                        color = TenshiClipB,
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(6.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color.Black.copy(alpha = 0.72f))
                                            .padding(horizontal = 5.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        } else {
                            TrimTextureView(
                                exoPlayer = exoPlayer,
                                onAttached = { tv ->
                                    textureViewRef = tv
                                    applyPreviewMatrix()
                                },
                                onDetached = { tv ->
                                    if (textureViewRef === tv) textureViewRef = null
                                },
                            )
                        }
                    }
                }
            }

            val playbackBar: @Composable () -> Unit = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(TenshiSurface)
                        .border(0.5.dp, TenshiBorder)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            color = Color.White,
                            shape = CircleShape,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(42.dp)
                                .clip(CircleShape)
                                .clickable { isPlaying = !isPlaying },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isPlaying) TenshiIcons.PauseBars else TenshiIcons.PlayTriangle,
                                    contentDescription = if (isPlaying) "Pausar" else "Reproduzir",
                                    tint = TenshiBackground,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Surface(
                            color = TenshiSurfaceElevated,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .heightIn(min = 40.dp)
                                .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    exoPlayer.seekTo((inPointSec * 1_000.0).roundToLong())
                                },
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                                Text(
                                    text = "Início",
                                    style = TenshiMonoStyle.copy(fontSize = 10.5.sp),
                                    color = TenshiTextSecondary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "%.2fs / %.2fs".format(inPointSec, clipDurSec),
                            style = TenshiMonoStyle,
                            color = TenshiTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Consome %.2fs p/ %.2fs".format(consumedSec, slotDurSec),
                            style = TenshiMonoStyle.copy(fontSize = 10.sp),
                            color = TenshiAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            val controlsColumn: @Composable (Modifier) -> Unit = { colModifier ->
                Column(
                    modifier = colModifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (isBoxMode && onSwitchBoxSide != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(BoxSide.A to "▲ Clip A (Cima)", BoxSide.B to "▼ Clip B (Baixo)").forEach { (side, label) ->
                                val selected = boxSide == side
                                val accentColor = if (side == BoxSide.A) TenshiClipA else TenshiClipB
                                Surface(
                                    color = if (selected) accentColor.copy(alpha = 0.2f) else TenshiSurface,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .heightIn(min = 44.dp)
                                        .border(
                                            1.dp,
                                            if (selected) accentColor else TenshiBorder,
                                            RoundedCornerShape(10.dp),
                                        )
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(enabled = !selected) {
                                            isPlaying = false
                                            onSwitchBoxSide(
                                                side,
                                                slipFrame.coerceIn(0L, maxSlipFrame),
                                                speed,
                                                cropX,
                                                cropY,
                                                boxScale,
                                                if (isRampTab) SpeedRampMath.sanitize(speedRamp, speed) else SpeedRampMath.EMPTY_RAMP,
                                            )
                                        },
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            ),
                                            color = if (selected) accentColor else TenshiTextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Filmstrip Moment Selector
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Início do clipe",
                                style = MaterialTheme.typography.labelMedium,
                                color = TenshiTextSecondary,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CompactNudgeChip("-1f") {
                                    slipFrame = (slipFrame - 1L).coerceIn(0L, maxSlipFrame)
                                }
                                CompactNudgeChip("+1f") {
                                    slipFrame = (slipFrame + 1L).coerceIn(0L, maxSlipFrame)
                                }
                                if (isBoxMode && (abs(cropX) > 0.01f || abs(cropY) > 0.01f || boxScale > 1.01f)) {
                                    CompactNudgeChip("Centralizar") {
                                        cropX = 0f
                                        cropY = 0f
                                        boxScale = 1f
                                    }
                                }
                            }
                        }

                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(58.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(TenshiSurface)
                                .border(1.dp, TenshiBorder, RoundedCornerShape(10.dp))
                                .pointerInput(clipUri, maxSlipFrame) {
                                    detectTapGestures { offset ->
                                        val pct = (offset.x / size.width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                                        slipFrame = (pct * maxSlipFrame).roundToLong().coerceIn(0L, maxSlipFrame)
                                    }
                                }
                                .pointerInput(clipUri, maxSlipFrame) {
                                    detectHorizontalDragGestures { change, _ ->
                                        change.consume()
                                        val pct = (change.position.x / size.width.coerceAtLeast(1).toFloat())
                                            .coerceIn(0f, 1f)
                                        slipFrame = (pct * maxSlipFrame).roundToLong().coerceIn(0L, maxSlipFrame)
                                    }
                                },
                        ) {
                            Row(modifier = Modifier.fillMaxSize()) {
                                if (filmstripFrames.isNotEmpty()) {
                                    filmstripFrames.forEach { frame ->
                                        Image(
                                            bitmap = frame,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight(),
                                        )
                                    }
                                } else {
                                    repeat(8) { idx ->
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                                .background(
                                                    if (idx % 2 == 0) TenshiSurfaceElevated else TenshiSurface
                                                ),
                                        )
                                    }
                                }
                            }

                            val totalPx = constraints.maxWidth.coerceAtLeast(1)
                            val leftFrac = (inPointSec / clipDurSec.coerceAtLeast(0.1)).toFloat().coerceIn(0f, 0.94f)
                            val rawWidthFrac = (consumedSec / clipDurSec.coerceAtLeast(0.1)).toFloat()
                            val widthFrac = rawWidthFrac.coerceIn(0.06f, (1f - leftFrac).coerceAtLeast(0.06f))
                            val winLeftPx = (leftFrac * totalPx).roundToInt()
                            val winWidthDp = (maxWidth * widthFrac).coerceAtLeast(18.dp)

                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(winLeftPx, 0) }
                                    .width(winWidthDp)
                                    .fillMaxHeight()
                                    .background(TenshiAccent.copy(alpha = 0.20f))
                                    .border(2.dp, TenshiAccent, RoundedCornerShape(4.dp)),
                            )
                        }
                    }

                    // Speed Control Card (Constant + After Effects-style Speed Ramp Curve)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(TenshiSurface)
                            .border(1.dp, TenshiBorder, RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(TenshiSurfaceElevated)
                                .border(1.dp, TenshiBorder, RoundedCornerShape(10.dp))
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf(false to "Constante", true to "Curva (Ramp)").forEach { (rampMode, label) ->
                                val selected = isRampTab == rampMode
                                Surface(
                                    color = if (selected) TenshiAccent.copy(alpha = 0.2f) else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 36.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { isRampTab = rampMode },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            ),
                                            color = if (selected) TenshiAccent else TenshiTextSecondary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }

                        if (isRampTab) {
                            SpeedRampEditor(
                                ramp = speedRamp,
                                fallbackSpeed = speed,
                                playheadNormT = if (isPlaying) liveNormT else null,
                                onRampChange = { speedRamp = it },
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column {
                                    Text(
                                        text = "VELOCIDADE",
                                        style = TenshiMonoStyle.copy(fontSize = 10.sp),
                                        color = TenshiTextSecondary,
                                    )
                                    Text(
                                        text = when {
                                            speed < 0.95f -> "Câmera lenta"
                                            speed > 1.05f -> "Acelerado"
                                            else -> "Velocidade normal"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TenshiAccent,
                                    )
                                }
                                Text(
                                    text = "%.2fx".format(speed),
                                    style = TenshiMonoStyle.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold),
                                    color = TenshiTextPrimary,
                                )
                            }

                            Slider(
                                value = speed,
                                onValueChange = { raw ->
                                    speed = ((raw * 20f).roundToInt() / 20f).coerceIn(0.25f, 4.0f)
                                    if (SpeedRampMath.isActive(speedRamp)) {
                                        speedRamp = SpeedRampMath.EMPTY_RAMP
                                    }
                                },
                                valueRange = 0.25f..4.0f,
                                colors = SliderDefaults.colors(
                                    thumbColor = TenshiAccent,
                                    activeTrackColor = TenshiAccent,
                                    inactiveTrackColor = TenshiBorder,
                                ),
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SPEED_PRESETS.forEach { preset ->
                                    val selected = abs(speed - preset) < 0.02f
                                    val label = if (preset == preset.toInt().toFloat()) {
                                        "${preset.toInt()}x"
                                    } else {
                                        "${preset}x"
                                    }
                                    Surface(
                                        color = if (selected) TenshiAccent.copy(alpha = 0.16f) else TenshiSurfaceElevated,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .defaultMinSize(minWidth = 52.dp, minHeight = 44.dp)
                                            .border(
                                                width = 1.dp,
                                                color = if (selected) TenshiAccent else TenshiBorder,
                                                shape = RoundedCornerShape(10.dp),
                                            )
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                speed = preset
                                                speedRamp = SpeedRampMath.EMPTY_RAMP
                                            },
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
                                            Text(
                                                text = label,
                                                style = TenshiMonoStyle,
                                                color = if (selected) TenshiAccent else TenshiTextSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.navigationBarsPadding().height(12.dp))
                }
            }

            if (isLandscapeCompact) {
                Row(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight(),
                    ) {
                        previewBlock(Modifier.fillMaxWidth().weight(1f))
                        playbackBar()
                    }
                    controlsColumn(Modifier.weight(0.58f).fillMaxHeight())
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    previewBlock(Modifier.fillMaxWidth().height(portraitPreviewHeight))
                    playbackBar()
                    controlsColumn(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun CompactNudgeChip(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        color = TenshiSurfaceElevated,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .defaultMinSize(minWidth = 40.dp, minHeight = 36.dp)
            .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
            Text(
                text = label,
                style = TenshiMonoStyle.copy(fontSize = 10.5.sp),
                color = TenshiTextPrimary,
                maxLines = 1,
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun TrimTextureView(
    exoPlayer: ExoPlayer,
    onAttached: (TextureView) -> Unit,
    onDetached: (TextureView) -> Unit,
) {
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).also { tv ->
                exoPlayer.setVideoTextureView(tv)
                tv.addOnLayoutChangeListener(
                    View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                        onAttached(tv)
                    }
                )
                onAttached(tv)
            }
        },
        onRelease = { tv ->
            exoPlayer.clearVideoTextureView(tv)
            onDetached(tv)
        },
        modifier = Modifier.fillMaxSize(),
    )
}
