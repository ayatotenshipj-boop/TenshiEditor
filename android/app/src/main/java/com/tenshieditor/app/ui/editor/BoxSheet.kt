package com.tenshieditor.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
 * - Override clip on a single Winner point without mutating the original Caixa.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoxSheet(
    boxes: List<ClipBox>,
    selectedSlot: TimelineSlot?,
    onCreateNewBox: () -> Unit,
    onToggleBoxSplitAxis: (boxId: String) -> Unit,
    onAssignBoxToSlot: (slotId: String, boxId: String) -> Unit,
    onAssignWinner: (slotId: String, side: BoxSide) -> Unit,
    onOverrideWinnerClip: (slotId: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = TenshiSurface,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Caixas (A vs. B)", style = MaterialTheme.typography.titleLarge)

            Button(
                onClick = onCreateNewBox,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("+ Nova Caixa (Clip A + Clip B)")
            }

            if (selectedSlot != null && boxes.isNotEmpty()) {
                HorizontalDivider(color = TenshiBorder)
                Text(
                    text = "Bloco selecionado (${selectedSlot.startFrame}..${selectedSlot.endFrame}f)",
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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

                if (selectedSlot.kind is SlotKind.Winner) {
                    OutlinedButton(
                        onClick = { onOverrideWinnerClip(selectedSlot.id) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Trocar clipe só neste ponto")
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
                        Text(box.name, style = MaterialTheme.typography.titleMedium)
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
