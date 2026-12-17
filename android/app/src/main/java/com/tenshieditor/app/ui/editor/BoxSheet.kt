package com.tenshieditor.app.ui.editor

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiBorderStrong
import com.tenshieditor.app.ui.theme.TenshiClipA
import com.tenshieditor.app.ui.theme.TenshiClipB
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiOnAccent
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextPrimary
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot

/**
 * Caixas (Exclusively Top 50% Clip A / Bottom 50% Clip B) & Winner inheritance sheet:
 * - Zero Left/Right split options.
 * - Create new Caixa, apply Caixa to selected slot, replace Clip A or B via MediaPickerScreen,
 *   or adjust Clip A / B start slip, speed (`0.25x..4.00x`), and vertical framing via ClipTrimSpeedScreen.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BoxSheet(
    boxes: List<ClipBox>,
    selectedSlot: TimelineSlot?,
    fps: Int,
    onCreateNewBox: () -> Unit,
    onAssignBoxToSlot: (slotId: String, boxId: String) -> Unit,
    onReplaceBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAssignWinner: (slotId: String, side: BoxSide) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val safeFps = fps.coerceAtLeast(30)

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
                Text("Caixas (Cima / Baixo)", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onCreateNewBox) {
                    Text("+ Nova Caixa", color = TenshiAccent, fontWeight = FontWeight.SemiBold)
                }
            }

            HorizontalDivider(color = TenshiBorder)

            if (selectedSlot != null && boxes.isNotEmpty()) {
                Text(
                    text = "Bloco selecionado (F${selectedSlot.startFrame}..F${selectedSlot.endFrame})",
                    style = TenshiMonoStyle,
                    color = TenshiTextSecondary,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val currentKind = selectedSlot.kind
                    FilterChip(
                        selected = currentKind is SlotKind.Winner && currentKind.side == BoxSide.A,
                        onClick = { onAssignWinner(selectedSlot.id, BoxSide.A) },
                        label = { Text("Vencedor A (Cima)") },
                    )
                    FilterChip(
                        selected = currentKind is SlotKind.Winner && currentKind.side == BoxSide.B,
                        onClick = { onAssignWinner(selectedSlot.id, BoxSide.B) },
                        label = { Text("Vencedor B (Baixo)") },
                    )
                }
            }

            if (boxes.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Crie sua Caixa 1 escolhendo Clip A (Cima 50%) e Clip B (Baixo 50%).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TenshiTextSecondary,
                    )
                    Button(
                        onClick = onCreateNewBox,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TenshiAccent,
                            contentColor = TenshiOnAccent,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("+ Criar Caixa 1 (Cima / Baixo)")
                    }
                }
            } else {
                boxes.forEach { box ->
                    BoxCard(
                        box = box,
                        fps = safeFps,
                        canAssignToSlot = selectedSlot != null,
                        onUseInSlot = {
                            selectedSlot?.let { slot ->
                                onAssignBoxToSlot(slot.id, box.id)
                                onDismiss()
                            }
                        },
                        onReplaceClip = { side -> onReplaceBoxClip(box.id, side) },
                        onAdjustClip = { side -> onAdjustBoxClip(box.id, side) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun BoxCard(
    box: ClipBox,
    fps: Int,
    canAssignToSlot: Boolean,
    onUseInSlot: () -> Unit,
    onReplaceClip: (BoxSide) -> Unit,
    onAdjustClip: (BoxSide) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(TenshiSurfaceElevated)
            .border(1.dp, TenshiBorder, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = box.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = "· Cima / Baixo",
                    style = TenshiMonoStyle.copy(fontSize = 10.sp),
                    color = TenshiAccent,
                    maxLines = 1,
                )
            }
            if (canAssignToSlot) {
                Surface(
                    color = TenshiAccent,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onUseInSlot),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                        Text(
                            text = "Usar no ponto",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = TenshiOnAccent,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Visual 50/50 Top-Bottom emblem
            Column(
                modifier = Modifier
                    .size(width = 48.dp, height = 68.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .border(1.dp, TenshiBorderStrong, RoundedCornerShape(6.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(TenshiClipA.copy(alpha = 0.34f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("A", style = TenshiMonoStyle.copy(fontSize = 10.sp), color = TenshiClipA)
                }
                HorizontalDivider(thickness = 1.dp, color = TenshiAccent)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(TenshiClipB.copy(alpha = 0.34f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("B", style = TenshiMonoStyle.copy(fontSize = 10.sp), color = TenshiClipB)
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BoxClipRow(
                    prefix = "▲ A:",
                    clipName = box.clipA.displayName.ifBlank { "Clip A (Cima)" },
                    slipSec = box.clipASlipFrame.toDouble() / fps.toDouble(),
                    speed = box.clipASpeed,
                    accentColor = TenshiClipA,
                    onReplace = { onReplaceClip(BoxSide.A) },
                    onAdjust = { onAdjustClip(BoxSide.A) },
                )
                BoxClipRow(
                    prefix = "▼ B:",
                    clipName = box.clipB.displayName.ifBlank { "Clip B (Baixo)" },
                    slipSec = box.clipBSlipFrame.toDouble() / fps.toDouble(),
                    speed = box.clipBSpeed,
                    accentColor = TenshiClipB,
                    onReplace = { onReplaceClip(BoxSide.B) },
                    onAdjust = { onAdjustClip(BoxSide.B) },
                )
            }
        }
    }
}

@Composable
private fun BoxClipRow(
    prefix: String,
    clipName: String,
    slipSec: Double,
    speed: Float,
    accentColor: Color,
    onReplace: () -> Unit,
    onAdjust: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(TenshiSurface)
            .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = prefix,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = accentColor,
                maxLines = 1,
            )
            Text(
                text = clipName,
                style = MaterialTheme.typography.labelMedium,
                color = TenshiTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "%.2fs · %.2fx".format(slipSec, speed),
                style = TenshiMonoStyle.copy(fontSize = 9.5.sp),
                color = TenshiTextSecondary,
                maxLines = 1,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                color = TenshiSurfaceElevated,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 38.dp)
                    .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onReplace),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(
                        text = "Trocar",
                        style = MaterialTheme.typography.labelSmall,
                        color = TenshiTextPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            Surface(
                color = accentColor.copy(alpha = 0.24f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 38.dp)
                    .border(1.dp, accentColor.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onAdjust),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(
                        text = "Ajustar",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = TenshiTextPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
