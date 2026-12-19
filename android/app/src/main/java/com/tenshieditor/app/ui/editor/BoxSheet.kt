package com.tenshieditor.app.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tenshieditor.app.media.DeviceVideoRepository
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
import com.tenshieditor.core.SavedCombo
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot

/**
 * First-class **Box Studio** sheet for managing Top 50% (Clip A) / Bottom 50% (Clip B) Caixas:
 * - Real 50/50 stacked video thumbnails (`56x76 dp`), usage badges (`Ativa aqui` / `Nx`).
 * - Filter (`Todas` / `★ Favoritas`), star favorite toggle, inline rename, duplicate, invert A↔B,
 *   safe delete with confirmation, per-side audio mute toggle, and `≥44-48 dp` Trocar / Ajustar CTAs.
 * - Strictly Top/Bottom split — zero Left/Right options.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BoxSheet(
    boxes: List<ClipBox>,
    slots: List<TimelineSlot> = emptyList(),
    selectedSlot: TimelineSlot?,
    fps: Int,
    savedCombos: List<SavedCombo> = emptyList(),
    hasUnfilledBeatSpace: Boolean = false,
    hasAudio: Boolean = false,
    activeRepeatBox: ClipBox? = null,
    inline: Boolean = false,
    onCreateNewBox: () -> Unit,
    onAssignBoxToSlot: (slotId: String, boxId: String) -> Unit,
    onReplaceBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAssignWinner: (slotId: String, side: BoxSide) -> Unit,
    onSelectSlot: (slotId: String, startFrame: Long) -> Unit = { _, _ -> },
    onAppendBoxToNextBeat: (boxId: String) -> Unit = {},
    onAppendWinnerToNextBeat: (side: BoxSide, sourceBoxId: String?) -> Unit = { _, _ -> },
    onFillRemainingBeatsWithBox: (boxId: String) -> Unit = {},
    onApplySavedCombo: (slotId: String, comboId: String) -> Unit = { _, _ -> },
    onAddFreeClip: () -> Unit = {},
    onDeleteSelectedSlot: () -> Unit = {},
    onRenameBox: (boxId: String, newName: String) -> Unit = { _, _ -> },
    onToggleFavorite: (boxId: String) -> Unit = {},
    onDuplicateBox: (boxId: String) -> Unit = {},
    onInvertBoxSides: (boxId: String) -> Unit = {},
    onDeleteBox: (boxId: String) -> Unit = {},
    onToggleBoxSideMute: (boxId: String, side: BoxSide) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val safeFps = fps.coerceAtLeast(30)
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ClipBox?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ClipBox?>(null) }

    val usageCounts = remember(slots) {
        val map = HashMap<String, Int>()
        slots.forEach { slot ->
            val id = when (val k = slot.kind) {
                is SlotKind.BoxSplit -> k.boxId
                is SlotKind.Winner -> if (k.overrideClip == null) k.inheritedFromBoxId else null
                is SlotKind.Clip -> null
            }
            if (id != null) {
                map[id] = (map[id] ?: 0) + 1
            }
        }
        map
    }
    val activeSlotBoxId = (selectedSlot?.kind as? SlotKind.BoxSplit)?.boxId
    val favoriteCount = remember(boxes) { boxes.count { it.isFavorite } }
    val visibleBoxes = remember(boxes, favoritesOnly) {
        val filtered = if (favoritesOnly) boxes.filter { it.isFavorite } else boxes
        filtered.sortedByDescending { it.isFavorite }
    }

    val sheetBody: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (inline) Modifier.heightIn(max = 380.dp) else Modifier)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Caixas", style = MaterialTheme.typography.titleMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onAddFreeClip,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("+ Vídeo livre", color = TenshiTextSecondary, fontSize = 12.sp)
                    }
                    TextButton(
                        onClick = onCreateNewBox,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("+ Nova Caixa", color = TenshiAccent, fontWeight = FontWeight.SemiBold)
                    }
                    if (inline) {
                        TextButton(
                            onClick = onDismiss,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("✕", color = TenshiTextSecondary, fontSize = 16.sp)
                        }
                    }
                }
            }

            // Beat pills row: quick jump across timeline slots without hiding the live preview
            if (slots.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    slots.forEachIndexed { index, slot ->
                        val isSelected = selectedSlot?.id == slot.id
                        val dotColor = when (val k = slot.kind) {
                            is SlotKind.BoxSplit -> TenshiAccent
                            is SlotKind.Winner -> if (k.side == BoxSide.A) TenshiClipA else TenshiClipB
                            is SlotKind.Clip -> TenshiTextSecondary
                        }
                        Surface(
                            color = if (isSelected) dotColor.copy(alpha = 0.22f) else TenshiSurfaceElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) dotColor else TenshiBorder,
                            ),
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectSlot(slot.id, slot.startFrame) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(dotColor),
                                )
                                Text(
                                    text = "${index + 1}",
                                    style = TenshiMonoStyle.copy(
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    ),
                                    color = if (isSelected) TenshiTextPrimary else TenshiTextSecondary,
                                )
                            }
                        }
                    }
                }
            }

            // Segmented mode selector for the currently selected slot: Cima/Baixo | Só A | Só B
            if (boxes.isNotEmpty() && selectedSlot != null) {
                val currentKind = selectedSlot.kind
                val isSplit = currentKind is SlotKind.BoxSplit
                val isWinA = currentKind is SlotKind.Winner && currentKind.side == BoxSide.A
                val isWinB = currentKind is SlotKind.Winner && currentKind.side == BoxSide.B
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(TenshiSurfaceElevated)
                        .border(1.dp, TenshiBorder, RoundedCornerShape(10.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val splitTargetBoxId = activeSlotBoxId ?: activeRepeatBox?.id ?: boxes.last().id
                    ModeSegmentButton(
                        label = "Cima / Baixo",
                        selected = isSplit,
                        accent = TenshiAccent,
                        modifier = Modifier.weight(1.25f),
                        onClick = { onAssignBoxToSlot(selectedSlot.id, splitTargetBoxId) },
                    )
                    ModeSegmentButton(
                        label = "Só A",
                        selected = isWinA,
                        accent = TenshiClipA,
                        modifier = Modifier.weight(0.9f),
                        onClick = { onAssignWinner(selectedSlot.id, BoxSide.A) },
                    )
                    ModeSegmentButton(
                        label = "Só B",
                        selected = isWinB,
                        accent = TenshiClipB,
                        modifier = Modifier.weight(0.9f),
                        onClick = { onAssignWinner(selectedSlot.id, BoxSide.B) },
                    )
                }
            }

            // "Usar de novo" saved combos strip
            if (savedCombos.isNotEmpty() && selectedSlot != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Usar de novo",
                        style = MaterialTheme.typography.labelSmall,
                        color = TenshiTextSecondary,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        savedCombos.forEach { combo ->
                            Surface(
                                color = TenshiSurfaceElevated,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, TenshiBorderStrong),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onApplySavedCombo(selectedSlot.id, combo.id) },
                            ) {
                                Text(
                                    text = combo.label.ifBlank { "Combo" },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TenshiTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (boxes.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = !favoritesOnly,
                        onClick = { favoritesOnly = false },
                        label = { Text("Todas (${boxes.size})") },
                    )
                    FilterChip(
                        selected = favoritesOnly,
                        onClick = { favoritesOnly = true },
                        label = { Text("★ Favoritas ($favoriteCount)") },
                    )
                    if (hasUnfilledBeatSpace && activeRepeatBox != null) {
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = { onFillRemainingBeatsWithBox(activeRepeatBox.id) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Repetir p/ vazias", color = TenshiAccent, fontSize = 12.sp)
                        }
                    }
                }
            }

            HorizontalDivider(color = TenshiBorder)

            if (boxes.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Escolha os clipes de cima (A) e de baixo (B) para montar sua primeira Caixa.",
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
                        Text("+ Criar Caixa 1")
                    }
                }
            } else if (visibleBoxes.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Nenhuma Caixa favorita ainda.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TenshiTextSecondary,
                    )
                    TextButton(onClick = { favoritesOnly = false }) {
                        Text("Mostrar todas", color = TenshiAccent)
                    }
                }
            } else {
                visibleBoxes.forEach { box ->
                    key(box.id) {
                        BoxStudioCard(
                            box = box,
                            fps = safeFps,
                            isActiveInSelectedSlot = activeSlotBoxId == box.id,
                            usageCount = usageCounts[box.id] ?: 0,
                            canAssignToSlot = selectedSlot != null,
                            onUseInSlot = {
                                selectedSlot?.let { slot ->
                                    onAssignBoxToSlot(slot.id, box.id)
                                }
                            },
                            onToggleFavorite = { onToggleFavorite(box.id) },
                            onRequestRename = {
                                renameTarget = box
                                renameDraft = box.name
                            },
                            onDuplicate = { onDuplicateBox(box.id) },
                            onInvertSides = { onInvertBoxSides(box.id) },
                            onRequestDelete = { deleteTarget = box },
                            onReplaceClip = { side -> onReplaceBoxClip(box.id, side) },
                            onAdjustClip = { side -> onAdjustBoxClip(box.id, side) },
                            onToggleSideMute = { side -> onToggleBoxSideMute(box.id, side) },
                        )
                    }
                }
            }

            // Footer: Limpar | Próxima batida → (or Concluir ✓)
            HorizontalDivider(color = TenshiBorder)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onDeleteSelectedSlot,
                    enabled = slots.size > 1 && selectedSlot != null,
                    modifier = Modifier.heightIn(min = 44.dp),
                    border = BorderStroke(1.dp, TenshiBorder),
                ) {
                    Text("Limpar", color = TenshiTextSecondary)
                }
                if (hasUnfilledBeatSpace && activeRepeatBox != null) {
                    OutlinedButton(
                        onClick = { onAppendWinnerToNextBeat(BoxSide.A, activeSlotBoxId ?: activeRepeatBox.id) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, TenshiClipA.copy(alpha = 0.5f)),
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Text("+★A", color = TenshiClipA, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onAppendWinnerToNextBeat(BoxSide.B, activeSlotBoxId ?: activeRepeatBox.id) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, TenshiClipB.copy(alpha = 0.5f)),
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Text("+★B", color = TenshiClipB, fontSize = 12.sp)
                    }
                    Button(
                        onClick = { onAppendBoxToNextBeat(activeRepeatBox.id) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TenshiAccent,
                            contentColor = TenshiOnAccent,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp),
                    ) {
                        Text(
                            text = if (hasAudio) "Próx. batida →" else "+ Bloco →",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TenshiAccent,
                            contentColor = TenshiOnAccent,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp),
                    ) {
                        Text("Concluir ✓")
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }

    if (inline) {
        Surface(
            color = TenshiSurface,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
            border = BorderStroke(1.dp, TenshiBorder),
            modifier = modifier.fillMaxWidth(),
        ) {
            sheetBody()
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = TenshiSurface,
            modifier = modifier,
        ) {
            sheetBody()
        }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Renomear Caixa") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { if (it.length <= 40) renameDraft = it },
                    singleLine = true,
                    label = { Text("Nome da Caixa") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Cancelar")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = renameDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            onRenameBox(target.id, trimmed)
                        }
                        renameTarget = null
                    },
                ) {
                    Text("Salvar", color = TenshiAccent)
                }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Excluir ${target.name}?") },
            text = {
                Text(
                    "Os blocos que usam esta Caixa serão reatribuídos automaticamente para outra Caixa existente (você pode Desfazer).",
                    color = TenshiTextSecondary,
                )
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("Cancelar")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteBox(target.id)
                        deleteTarget = null
                    },
                ) {
                    Text("Excluir", color = TenshiClipB)
                }
            },
        )
    }
}

@Composable
private fun BoxStudioCard(
    box: ClipBox,
    fps: Int,
    isActiveInSelectedSlot: Boolean,
    usageCount: Int,
    canAssignToSlot: Boolean,
    onUseInSlot: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRequestRename: () -> Unit,
    onDuplicate: () -> Unit,
    onInvertSides: () -> Unit,
    onRequestDelete: () -> Unit,
    onReplaceClip: (BoxSide) -> Unit,
    onAdjustClip: (BoxSide) -> Unit,
    onToggleSideMute: (BoxSide) -> Unit,
) {
    val context = LocalContext.current
    var overflowOpen by remember { mutableStateOf(false) }

    val thumbA by produceState<ImageBitmap?>(initialValue = null, key1 = box.clipA.uri) {
        value = DeviceVideoRepository.loadThumbnailForUri(context, box.clipA.uri, maxEdgePx = 180)
    }
    val thumbB by produceState<ImageBitmap?>(initialValue = null, key1 = box.clipB.uri) {
        value = DeviceVideoRepository.loadThumbnailForUri(context, box.clipB.uri, maxEdgePx = 180)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(TenshiSurfaceElevated)
            .border(
                width = if (isActiveInSelectedSlot) 1.5.dp else 1.dp,
                color = if (isActiveInSelectedSlot) TenshiAccent else TenshiBorder,
                shape = RoundedCornerShape(14.dp),
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                color = if (box.isFavorite) TenshiAccent.copy(alpha = 0.18f) else TenshiSurface,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(38.dp)
                    .border(
                        1.dp,
                        if (box.isFavorite) TenshiAccent else TenshiBorder,
                        RoundedCornerShape(8.dp),
                    )
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleFavorite),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (box.isFavorite) "★" else "☆",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (box.isFavorite) TenshiAccent else TenshiTextSecondary,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onRequestRename)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text(
                    text = box.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val badge = when {
                    isActiveInSelectedSlot -> "Ativa aqui • ${usageCount}x na timeline"
                    usageCount > 0 -> "Usada ${usageCount}x na timeline"
                    else -> "Pronta para usar"
                }
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isActiveInSelectedSlot) TenshiAccent else TenshiTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (canAssignToSlot) {
                Surface(
                    color = if (isActiveInSelectedSlot) TenshiAccent.copy(alpha = 0.2f) else TenshiAccent,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onUseInSlot),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                        Text(
                            text = if (isActiveInSelectedSlot) "Ativa" else "Usar",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (isActiveInSelectedSlot) TenshiAccent else TenshiOnAccent,
                            maxLines = 1,
                        )
                    }
                }
            }

            Box {
                Surface(
                    color = TenshiSurface,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(38.dp)
                        .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { overflowOpen = true },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "⋮",
                            style = MaterialTheme.typography.titleMedium,
                            color = TenshiTextPrimary,
                        )
                    }
                }
                DropdownMenu(
                    expanded = overflowOpen,
                    onDismissRequest = { overflowOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Renomear") },
                        onClick = {
                            overflowOpen = false
                            onRequestRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Inverter A ↔ B", color = TenshiAccent) },
                        onClick = {
                            overflowOpen = false
                            onInvertSides()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicar Caixa") },
                        onClick = {
                            overflowOpen = false
                            onDuplicate()
                        },
                    )
                    HorizontalDivider(color = TenshiBorder)
                    DropdownMenuItem(
                        text = { Text("Excluir Caixa", color = TenshiClipB) },
                        onClick = {
                            overflowOpen = false
                            onRequestDelete()
                        },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Real 50/50 Top-Bottom video thumbnail stack
            Column(
                modifier = Modifier
                    .size(width = 56.dp, height = 78.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, TenshiBorderStrong, RoundedCornerShape(8.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(TenshiClipA.copy(alpha = 0.25f)),
                ) {
                    if (thumbA != null) {
                        Image(
                            bitmap = thumbA!!,
                            contentDescription = "Clip A",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Text(
                        text = "A",
                        style = TenshiMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                        color = TenshiClipA,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(2.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 3.dp, vertical = 1.dp),
                    )
                }
                HorizontalDivider(thickness = 1.5.dp, color = TenshiAccent)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(TenshiClipB.copy(alpha = 0.25f)),
                ) {
                    if (thumbB != null) {
                        Image(
                            bitmap = thumbB!!,
                            contentDescription = "Clip B",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Text(
                        text = "B",
                        style = TenshiMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                        color = TenshiClipB,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(2.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 3.dp, vertical = 1.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BoxClipRow(
                    prefix = "▲ A",
                    clipName = box.clipA.displayName.ifBlank { "Clip A (Cima)" },
                    slipSec = box.clipASlipFrame.toDouble() / fps.toDouble(),
                    speed = box.clipASpeed,
                    isMuted = box.clipAMuted,
                    accentColor = TenshiClipA,
                    onToggleMute = { onToggleSideMute(BoxSide.A) },
                    onReplace = { onReplaceClip(BoxSide.A) },
                    onAdjust = { onAdjustClip(BoxSide.A) },
                )
                BoxClipRow(
                    prefix = "▼ B",
                    clipName = box.clipB.displayName.ifBlank { "Clip B (Baixo)" },
                    slipSec = box.clipBSlipFrame.toDouble() / fps.toDouble(),
                    speed = box.clipBSpeed,
                    isMuted = box.clipBMuted,
                    accentColor = TenshiClipB,
                    onToggleMute = { onToggleSideMute(BoxSide.B) },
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
    isMuted: Boolean,
    accentColor: Color,
    onToggleMute: () -> Unit,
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
                text = "%.1fs · %.2fx".format(slipSec, speed),
                style = TenshiMonoStyle.copy(fontSize = 9.5.sp),
                color = TenshiTextSecondary,
                maxLines = 1,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                color = if (isMuted) TenshiSurfaceElevated else TenshiAccent.copy(alpha = 0.16f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 42.dp)
                    .border(
                        1.dp,
                        if (isMuted) TenshiBorder else TenshiAccent.copy(alpha = 0.55f),
                        RoundedCornerShape(8.dp),
                    )
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleMute),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(
                        text = if (isMuted) "Mudo" else "Som",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isMuted) TenshiTextSecondary else TenshiAccent,
                        maxLines = 1,
                    )
                }
            }
            Surface(
                color = TenshiSurfaceElevated,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 42.dp)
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
                    .heightIn(min = 42.dp)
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

@Composable
private fun ModeSegmentButton(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) accent.copy(alpha = 0.22f) else Color.Transparent,
        shape = RoundedCornerShape(8.dp),
        border = if (selected) BorderStroke(1.dp, accent) else null,
        modifier = modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) accent else TenshiTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
