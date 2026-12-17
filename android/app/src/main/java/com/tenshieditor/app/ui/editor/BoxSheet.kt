package com.tenshieditor.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.SplitAxis
import com.tenshieditor.core.TimelineSlot

/**
 * Caixas (A vs. B) & Winner inheritance sheet:
 * - Create new Caixas (defaults to Top/Bottom with a quick per-Caixa toggle to Left/Right).
 * - Place / repeat / reuse any Caixa on the selected timeline slot.
 * - Pick Winner A or B inheriting the clip from the prior Caixa without duplicating files.
 * - Adjust Winner Slip (clip start offset) or override clip on a single Winner point.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BoxSheet(
    boxes: List<ClipBox>,
    selectedSlot: TimelineSlot?,
    onCreateNewBox: () -> Unit,
    onToggleBoxSplitAxis: (boxId: String) -> Unit,
    onAssignBoxToSlot: (slotId: String, boxId: String) -> Unit,
    onAssignWinner: (slotId: String, side: BoxSide) -> Unit,
    onOverrideWinnerClip: (slotId: String) -> Unit,
    onUpdateWinnerSlip: (slotId: String, requestedSlipFrame: Long) -> Unit,
    onResetWinnerCrop: (slotId: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = TenshiSurface,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Caixas (A vs. B)", style = MaterialTheme.typography.titleLarge)

            Button(
                onClick = onCreateNewBox,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("+ Nova Caixa (Clip A + Clip B)")
            }

            if (selectedSlot != null && boxes.isNotEmpty()) {
                HorizontalDivider(color = TenshiBorder)
                Text(
                    text = "Bloco selecionado (${selectedSlot.startFrame}..${selectedSlot.endFrame}f)",
                    style = MaterialTheme.typography.titleMedium,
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
                        label = { Text("Ponto: A (herdar)") },
                    )
                    FilterChip(
                        selected = currentKind is SlotKind.Winner && currentKind.side == BoxSide.B,
                        onClick = { onAssignWinner(selectedSlot.id, BoxSide.B) },
                        label = { Text("Ponto: B (herdar)") },
                    )
                }

                val winnerKind = selectedSlot.kind as? SlotKind.Winner
                if (winnerKind != null) {
                    Text(
                        text = "Deslocamento do clipe (Slip): ${winnerKind.slipFrame} frames",
                        style = MaterialTheme.typography.labelMedium,
                        color = TenshiTextSecondary,
                    )
                    val compactPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onUpdateWinnerSlip(selectedSlot.id, (winnerKind.slipFrame - 15L).coerceAtLeast(0L)) },
                            contentPadding = compactPadding,
                        ) {
                            Text("-15f")
                        }
                        OutlinedButton(
                            onClick = { onUpdateWinnerSlip(selectedSlot.id, (winnerKind.slipFrame - 5L).coerceAtLeast(0L)) },
                            contentPadding = compactPadding,
                        ) {
                            Text("-5f")
                        }
                        OutlinedButton(
                            onClick = { onUpdateWinnerSlip(selectedSlot.id, winnerKind.slipFrame + 5L) },
                            contentPadding = compactPadding,
                        ) {
                            Text("+5f")
                        }
                        OutlinedButton(
                            onClick = { onUpdateWinnerSlip(selectedSlot.id, winnerKind.slipFrame + 15L) },
                            contentPadding = compactPadding,
                        ) {
                            Text("+15f")
                        }
                        OutlinedButton(
                            onClick = { onUpdateWinnerSlip(selectedSlot.id, 0L) },
                            contentPadding = compactPadding,
                        ) {
                            Text("Zerar")
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(onClick = { onOverrideWinnerClip(selectedSlot.id) }) {
                            Text("Trocar clipe só neste ponto")
                        }
                        OutlinedButton(onClick = { onResetWinnerCrop(selectedSlot.id) }) {
                            Text("Resetar zoom/pan")
                        }
                    }
                }
            }

            HorizontalDivider(color = TenshiBorder)

            if (boxes.isEmpty()) {
                Text(
                    text = "Crie sua Caixa 1 escolhendo Clip A e Clip B para começar.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TenshiTextSecondary,
                )
            } else {
                boxes.forEach { box ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(TenshiSurfaceElevated)
                            .border(1.dp, TenshiBorder, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = box.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val splitLabel = if (box.splitAxis == SplitAxis.TOP_BOTTOM) {
                            "Divisão: Cima / Baixo (padrão WIS)"
                        } else {
                            "Divisão: Esquerda / Direita"
                        }
                        Text(
                            text = splitLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = TenshiTextSecondary,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(onClick = { onToggleBoxSplitAxis(box.id) }) {
                                Text(
                                    if (box.splitAxis == SplitAxis.TOP_BOTTOM) {
                                        "Alternar p/ Lado a Lado"
                                    } else {
                                        "Alternar p/ Cima/Baixo"
                                    }
                                )
                            }
                            if (selectedSlot != null) {
                                Button(onClick = { onAssignBoxToSlot(selectedSlot.id, box.id) }) {
                                    Text("Usar neste bloco")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
