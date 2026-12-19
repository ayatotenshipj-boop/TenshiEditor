package com.tenshieditor.app.ui.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tenshieditor.app.ui.theme.LocalTenshiMotion
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiBorderStrong
import com.tenshieditor.app.ui.theme.TenshiClipB
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiOnAccent
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextPrimary
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.app.ui.theme.TenshiTextTertiary
import kotlinx.coroutines.launch

private enum class SyncTab(val label: String) {
    AUTO("Auto"),
    XML("XML"),
    MANUAL("Manual"),
}

/**
 * 3-tab Beat Synchronization modal matching WIS Base prototype 1:1:
 * - Auto (Kicks): waveform + markers preview, BPM/count, 3-step sensitivity slider.
 * - XML / .amproj: secure Rust import with markers preview.
 * - Manual (Tap): live scrolling waveform under fixed `#00E5B8` center needle,
 *   Play/Pause, Zerar, Desfazer, large `MARCAR BATIDA ◆` CTA, and pins list with `-1f` / `+1f` / `×`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SyncSheet(
    hasAudio: Boolean,
    audioDisplayName: String?,
    audioVolume: Float = 1.0f,
    audioMuted: Boolean = false,
    detectedBpm: Float,
    sensitivity: Float,
    applyMode: BeatApplyMode = BeatApplyMode.REPLACE,
    rangeStartFrame: Long? = null,
    rangeEndFrame: Long? = null,
    beatMarkerFrames: List<Long>,
    waveformPeaks: List<Float>,
    currentFrame: Long,
    totalFrames: Long,
    fps: Int,
    isPlaying: Boolean,
    canUndoTap: Boolean,
    onPickAudioForAutoSync: () -> Unit,
    onExtractAudioFromVideo: () -> Unit = {},
    onAudioVolumeChange: (Float) -> Unit = {},
    onToggleAudioMute: () -> Unit = {},
    onSensitivityChange: (Float) -> Unit,
    onSensitivityCommit: () -> Unit = {},
    onApplyModeChange: (BeatApplyMode) -> Unit = {},
    onRangeChange: (startFrame: Long?, endFrame: Long?) -> Unit = { _, _ -> },
    onImportXmlOrAmproj: () -> Unit,
    onTogglePlayback: () -> Unit,
    onOpenLiveTapSync: () -> Unit,
    onTapSync: () -> Unit,
    onUndoTapSync: () -> Unit,
    onClearBeats: () -> Unit,
    onJumpToFrame: (Long) -> Unit,
    onNudgeMarker: (markerFrame: Long, deltaFrames: Long) -> Unit,
    onRemoveMarker: (markerFrame: Long) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeTab by rememberSaveable { mutableStateOf(SyncTab.AUTO) }
    var confirmClearBeats by remember { mutableStateOf(false) }
    val safeFps = fps.coerceAtLeast(30)
    val motion = LocalTenshiMotion.current
    val scope = rememberCoroutineScope()
    val tapWave = remember { Animatable(0f) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = TenshiSurface,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Sincronia de Batidas", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onDismiss) {
                    Text("Fechar", color = TenshiTextSecondary)
                }
            }

            // Audio status bar / Audio-first gate
            if (!hasAudio) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(TenshiSurfaceElevated)
                        .border(1.dp, TenshiAccent.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Adicione um áudio primeiro",
                        style = MaterialTheme.typography.titleMedium,
                        color = TenshiTextPrimary,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "As batidas só podem ser contabilizadas depois que uma música ou áudio for adicionado ao projeto.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TenshiTextSecondary,
                        textAlign = TextAlign.Center,
                    )
                    Button(
                        onClick = onPickAudioForAutoSync,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TenshiAccent,
                            contentColor = TenshiOnAccent,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Adicionar Áudio", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = onExtractAudioFromVideo,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Extrair áudio de vídeo", color = TenshiAccent)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TenshiSurfaceElevated)
                        .border(1.dp, TenshiBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "♪ ${sanitizeAudioDisplayName(audioDisplayName)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = TenshiTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(onClick = onPickAudioForAutoSync) {
                                Text("Trocar", color = TenshiAccent)
                            }
                            TextButton(onClick = onExtractAudioFromVideo) {
                                Text("De vídeo", color = TenshiTextSecondary)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MiniActionChip(
                            label = if (audioMuted) "Mudo" else "Som",
                            highlighted = !audioMuted,
                            textColor = if (audioMuted) TenshiClipB else TenshiAccent,
                            onClick = onToggleAudioMute,
                        )
                        Slider(
                            value = if (audioMuted) 0f else audioVolume.coerceIn(0f, 1.5f),
                            onValueChange = onAudioVolumeChange,
                            valueRange = 0f..1.5f,
                            modifier = Modifier.weight(1f),
                            thumb = {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(TenshiAccent)
                                        .border(2.dp, TenshiSurface, CircleShape),
                                )
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = TenshiAccent,
                                activeTrackColor = TenshiAccent,
                                inactiveTrackColor = TenshiBorder,
                            ),
                        )
                        Text(
                            text = "${if (audioMuted) 0 else (audioVolume * 100f).toInt()}%",
                            style = TenshiMonoStyle.copy(fontSize = 11.sp),
                            color = TenshiTextSecondary,
                        )
                    }
                }
            }

            // 3 Tabs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SyncTab.entries.forEach { tab ->
                    val selected = tab == activeTab
                    Surface(
                        color = if (selected) TenshiAccent.copy(alpha = 0.16f) else TenshiSurfaceElevated,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                            .border(
                                width = 1.dp,
                                color = if (selected) TenshiAccent.copy(alpha = 0.55f) else TenshiBorder,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { activeTab = tab },
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (selected) TenshiAccent else TenshiTextSecondary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (hasAudio && activeTab != SyncTab.MANUAL) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BeatApplyMode.entries.forEach { mode ->
                        val selected = mode == applyMode
                        Surface(
                            color = if (selected) TenshiAccent.copy(alpha = 0.16f) else TenshiSurfaceElevated,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 38.dp)
                                .border(
                                    1.dp,
                                    if (selected) TenshiAccent.copy(alpha = 0.6f) else TenshiBorder,
                                    RoundedCornerShape(8.dp),
                                )
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onApplyModeChange(mode) },
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (selected) TenshiAccent else TenshiTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (applyMode == BeatApplyMode.RANGE) {
                    val startLabel = rangeStartFrame?.let { "%.1fs".format(it.toDouble() / safeFps) } ?: "0.0s"
                    val endLabel = rangeEndFrame?.let { "%.1fs".format(it.toDouble() / safeFps) }
                        ?: "%.1fs".format(totalFrames.toDouble() / safeFps)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MiniActionChip("In: $startLabel", highlighted = rangeStartFrame != null) {
                            onRangeChange(currentFrame, rangeEndFrame)
                        }
                        MiniActionChip("Out: $endLabel", highlighted = rangeEndFrame != null) {
                            onRangeChange(rangeStartFrame, currentFrame)
                        }
                        if (rangeStartFrame != null || rangeEndFrame != null) {
                            MiniActionChip("Limpar", highlighted = false) {
                                onRangeChange(null, null)
                            }
                        }
                    }
                }
            }

            when (activeTab) {
                SyncTab.AUTO -> {
                    SyncOverviewCanvas(
                        waveformPeaks = waveformPeaks,
                        beatMarkerFrames = beatMarkerFrames,
                        totalFrames = totalFrames,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(84.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Batidas: ${beatMarkerFrames.size}",
                            style = TenshiMonoStyle,
                            color = TenshiAccent,
                        )
                        Text(
                            text = if (detectedBpm > 0f) "BPM médio: ${detectedBpm.toInt()}" else "BPM: —",
                            style = TenshiMonoStyle,
                            color = TenshiTextPrimary,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val densityLabel = when {
                            sensitivity <= 0.33f -> "Só Kicks fortes"
                            sensitivity <= 0.66f -> "Kicks principais"
                            else -> "Kicks + Snares"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Sensibilidade", style = MaterialTheme.typography.bodyMedium)
                            Text(densityLabel, style = TenshiMonoStyle, color = TenshiAccent)
                        }
                        Slider(
                            value = sensitivity,
                            onValueChange = onSensitivityChange,
                            onValueChangeFinished = onSensitivityCommit,
                            enabled = hasAudio,
                            valueRange = 0f..1f,
                            thumb = {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(if (hasAudio) TenshiAccent else TenshiBorderStrong)
                                        .border(2.dp, TenshiSurface, CircleShape),
                                )
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = TenshiAccent,
                                activeTrackColor = TenshiAccent,
                                inactiveTrackColor = TenshiBorder,
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Fortes", style = MaterialTheme.typography.labelSmall, color = TenshiTextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Principais", style = MaterialTheme.typography.labelSmall, color = TenshiTextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("+ Snares", style = MaterialTheme.typography.labelSmall, color = TenshiTextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                SyncTab.XML -> {
                    SyncOverviewCanvas(
                        waveformPeaks = waveformPeaks,
                        beatMarkerFrames = beatMarkerFrames,
                        totalFrames = totalFrames,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(74.dp),
                    )
                    Text(
                        text = "Importa marcadores de batida (.xml ou .amproj).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TenshiTextSecondary,
                    )
                    OutlinedButton(
                        onClick = onImportXmlOrAmproj,
                        enabled = hasAudio,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            "Importar XML / .amproj",
                            color = if (hasAudio) TenshiAccent else TenshiTextTertiary,
                        )
                    }
                }

                SyncTab.MANUAL -> {
                    // Live scrolling waveform under fixed #00E5B8 center needle
                    ManualScrollingWaveBox(
                        waveformPeaks = waveformPeaks,
                        beatMarkerFrames = beatMarkerFrames,
                        currentFrame = currentFrame,
                        totalFrames = totalFrames,
                        fps = safeFps,
                        tapWaveProgress = tapWave.value,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(76.dp),
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MiniActionChip(
                                label = if (isPlaying) "Pause" else "Play",
                                highlighted = isPlaying,
                                enabled = hasAudio,
                                onClick = onTogglePlayback,
                            )
                            MiniActionChip(
                                label = "Zerar",
                                highlighted = false,
                                enabled = hasAudio && beatMarkerFrames.isNotEmpty(),
                                onClick = { confirmClearBeats = true },
                            )
                            MiniActionChip(
                                label = "Desfazer",
                                highlighted = false,
                                enabled = hasAudio && canUndoTap,
                                onClick = onUndoTapSync,
                            )
                        }
                        val sec = currentFrame.toDouble() / safeFps.toDouble()
                        Text(
                            text = "%02d:%04.1f".format((sec / 60).toInt(), sec % 60.0),
                            style = TenshiMonoStyle,
                            color = TenshiAccent,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }

                    // Large MARCAR BATIDA ◆ button
                    Surface(
                        color = if (hasAudio) TenshiAccent.copy(alpha = 0.14f) else TenshiSurfaceElevated,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .border(
                                2.dp,
                                if (hasAudio) TenshiAccent else TenshiBorder,
                                RoundedCornerShape(14.dp),
                            )
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = hasAudio) {
                                onTapSync()
                                if (motion.animationsEnabled && motion.durationMs > 0) {
                                    scope.launch {
                                        tapWave.snapTo(0.01f)
                                        tapWave.animateTo(1f, tween(motion.durationMs))
                                        tapWave.snapTo(0f)
                                    }
                                }
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "MARCAR BATIDA ◆",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = if (hasAudio) TenshiAccent else TenshiTextTertiary,
                            )
                        }
                    }

                    // Pins list with -1f / +1f / ×
                    if (beatMarkerFrames.isEmpty()) {
                        Text(
                            text = if (hasAudio) {
                                "Dê Play e toque em MARCAR BATIDA ◆ no ritmo."
                            } else {
                                "Adicione um áudio acima para liberar a marcação."
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = TenshiTextSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                        )
                    } else {
                        val uniqueBeatFrames = remember(beatMarkerFrames) {
                            beatMarkerFrames.distinct().sorted()
                        }
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp, max = 260.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            itemsIndexed(
                                items = uniqueBeatFrames,
                                key = { _, frame -> frame },
                            ) { idx, frame ->
                                val sec = frame.toDouble() / safeFps.toDouble()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(TenshiSurfaceElevated)
                                        .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.CenterStart,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 40.dp)
                                            .clickable { onJumpToFrame(frame) },
                                    ) {
                                        Text(
                                            text = "◆${idx + 1} · %.2fs (f$frame)".format(sec),
                                            style = TenshiMonoStyle.copy(fontSize = 11.sp),
                                            color = TenshiAccent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        MiniActionChip("-1f", false) { onNudgeMarker(frame, -1L) }
                                        MiniActionChip("+1f", false) { onNudgeMarker(frame, 1L) }
                                        MiniActionChip("×", false, textColor = TenshiClipB) {
                                            onRemoveMarker(frame)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    TextButton(
                        onClick = onOpenLiveTapSync,
                        enabled = hasAudio,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Text(
                            "Marcar sobre o vídeo",
                            color = if (hasAudio) TenshiTextSecondary else TenshiTextTertiary,
                        )
                    }
                }
            }

            HorizontalDivider(color = TenshiBorder)

            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = TenshiAccent,
                    contentColor = TenshiOnAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Aplicar na Timeline", style = MaterialTheme.typography.labelLarge)
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (confirmClearBeats) {
        AlertDialog(
            onDismissRequest = { confirmClearBeats = false },
            title = { Text("Zerar todas as batidas?") },
            text = {
                Text("Todas as ${beatMarkerFrames.size} batidas marcadas serão removidas da timeline.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearBeats = false
                        onClearBeats()
                    },
                ) {
                    Text("Zerar", color = TenshiClipB)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearBeats = false }) {
                    Text("Cancelar")
                }
            },
        )
    }
}

@Composable
private fun SyncOverviewCanvas(
    waveformPeaks: List<Float>,
    beatMarkerFrames: List<Long>,
    totalFrames: Long,
    modifier: Modifier = Modifier,
) {
    val safeTotal = totalFrames.coerceAtLeast(1L).toFloat()
    val diamondPath = remember { Path() }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(TenshiBackground)
            .border(1.dp, TenshiBorder, RoundedCornerShape(12.dp))
            .padding(4.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val midY = size.height / 2f
            val waveStroke = 1.5.dp.toPx()
            val beatStroke = 1.25.dp.toPx()
            val dHalf = 4.dp.toPx()
            val dTop = 2.dp.toPx()

            if (waveformPeaks.isNotEmpty()) {
                val step = size.width / waveformPeaks.size.toFloat()
                waveformPeaks.forEachIndexed { idx, p ->
                    val x = idx * step
                    val h = (p.coerceIn(0.08f, 1f) * size.height * 0.42f)
                    drawLine(
                        color = TenshiTextSecondary.copy(alpha = 0.45f),
                        start = Offset(x, midY - h),
                        end = Offset(x, midY + h),
                        strokeWidth = waveStroke,
                    )
                }
            }
            beatMarkerFrames.forEach { frame ->
                val x = (frame.toFloat() / safeTotal).coerceIn(0f, 1f) * size.width
                drawLine(
                    color = TenshiAccent,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = beatStroke,
                )
                diamondPath.reset()
                diamondPath.moveTo(x, dTop)
                diamondPath.lineTo(x + dHalf, dTop + dHalf)
                diamondPath.lineTo(x, dTop + dHalf * 2f)
                diamondPath.lineTo(x - dHalf, dTop + dHalf)
                diamondPath.close()
                drawPath(path = diamondPath, color = TenshiAccent)
            }
        }
    }
}

@Composable
private fun ManualScrollingWaveBox(
    waveformPeaks: List<Float>,
    beatMarkerFrames: List<Long>,
    currentFrame: Long,
    totalFrames: Long,
    fps: Int,
    tapWaveProgress: Float,
    modifier: Modifier = Modifier,
) {
    val diamondPath = remember { Path() }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(TenshiBackground)
            .border(1.dp, TenshiBorder, RoundedCornerShape(12.dp)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val midY = size.height / 2f
            val pxPerSec = 96.dp.toPx()
            val pxPerFrame = pxPerSec / fps.coerceAtLeast(30).toFloat()
            val waveStroke = 1.6.dp.toPx()
            val beatStroke = 1.5.dp.toPx()
            val needleStroke = 1.8.dp.toPx()
            val dHalf = 4.dp.toPx()
            val dTop = 2.dp.toPx()

            if (waveformPeaks.isNotEmpty() && totalFrames > 0L) {
                val framesPerBucket = totalFrames.toFloat() / waveformPeaks.size.toFloat()
                waveformPeaks.forEachIndexed { idx, p ->
                    val x = cx + (idx * framesPerBucket - currentFrame.toFloat()) * pxPerFrame
                    if (x in 0f..size.width) {
                        val h = p.coerceIn(0.1f, 1f) * size.height * 0.40f
                        drawLine(
                            color = TenshiTextSecondary.copy(alpha = 0.50f),
                            start = Offset(x, midY - h),
                            end = Offset(x, midY + h),
                            strokeWidth = waveStroke,
                        )
                    }
                }
            }

            beatMarkerFrames.forEach { frame ->
                val x = cx + (frame - currentFrame) * pxPerFrame
                if (x in -dHalf * 2f..(size.width + dHalf * 2f)) {
                    drawLine(
                        color = TenshiAccent,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = beatStroke,
                    )
                    diamondPath.reset()
                    diamondPath.moveTo(x, dTop)
                    diamondPath.lineTo(x + dHalf, dTop + dHalf)
                    diamondPath.lineTo(x, dTop + dHalf * 2f)
                    diamondPath.lineTo(x - dHalf, dTop + dHalf)
                    diamondPath.close()
                    drawPath(path = diamondPath, color = TenshiAccent)
                }
            }

            // Expanding tap ripple wave (dp-scaled)
            if (tapWaveProgress > 0.01f) {
                val radius = (8.dp.toPx() + tapWaveProgress * 32.dp.toPx())
                drawCircle(
                    color = TenshiAccent.copy(alpha = (1f - tapWaveProgress).coerceIn(0f, 1f)),
                    radius = radius,
                    center = Offset(cx, midY),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }

            // Fixed central #00E5B8 needle
            drawLine(
                color = TenshiAccent,
                start = Offset(cx, 0f),
                end = Offset(cx, size.height),
                strokeWidth = needleStroke,
            )
        }
    }
}

@Composable
private fun MiniActionChip(
    label: String,
    highlighted: Boolean,
    enabled: Boolean = true,
    textColor: Color = if (highlighted) TenshiAccent else TenshiTextPrimary,
    onClick: () -> Unit,
) {
    Surface(
        color = if (highlighted) TenshiAccent.copy(alpha = 0.16f) else TenshiSurfaceElevated,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .defaultMinSize(minWidth = 40.dp, minHeight = 38.dp)
            .border(
                width = 1.dp,
                color = if (highlighted) TenshiAccent else TenshiBorder,
                shape = RoundedCornerShape(8.dp),
            )
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 9.dp)) {
            Text(
                text = label,
                style = TenshiMonoStyle.copy(fontSize = 10.5.sp),
                color = if (enabled) textColor else TenshiTextTertiary,
                maxLines = 1,
            )
        }
    }
}
