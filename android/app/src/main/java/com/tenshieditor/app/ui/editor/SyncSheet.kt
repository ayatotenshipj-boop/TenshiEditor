package com.tenshieditor.app.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiTextSecondary

/**
 * Sync modal window: opens, configures beat synchronization (Auto Kicks, XML/.amproj, or Tap-to-sync),
 * closes, and frees the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncSheet(
    detectedBpm: Float,
    sensitivity: Float,
    markerCount: Int,
    canUndoTap: Boolean,
    onPickAudioForAutoSync: () -> Unit,
    onSensitivityChange: (Float) -> Unit,
    onImportXmlOrAmproj: () -> Unit,
    onTapSync: () -> Unit,
    onUndoTapSync: () -> Unit,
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
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Sincronia", style = MaterialTheme.typography.titleLarge)
            Text(
                text = if (detectedBpm > 0f) {
                    "BPM estimado: %.1f • %d batidas ativas".format(detectedBpm, markerCount)
                } else {
                    "$markerCount batidas ativas na timeline"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = TenshiTextSecondary,
            )

            // 1. Automatic Kick-prioritized Sync
            Button(
                onClick = onPickAudioForAutoSync,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Sincronia automática (prioridade em Kicks)")
            }

            Column {
                val densityLabel = when {
                    sensitivity <= 0.30f -> "Só Kicks fortes"
                    sensitivity <= 0.55f -> "Kicks principais"
                    else -> "Kicks + Snares / batidas secundárias"
                }
                Text(
                    text = "Sensibilidade / Densidade: $densityLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = TenshiTextSecondary,
                )
                Slider(
                    value = sensitivity,
                    onValueChange = onSensitivityChange,
                    valueRange = 0f..1f,
                )
            }

            HorizontalDivider(color = TenshiBorder)

            // 2. Import XML / .amproj (processed in Rust beat_parser.rs)
            OutlinedButton(
                onClick = onImportXmlOrAmproj,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Importar XML / .amproj")
            }

            HorizontalDivider(color = TenshiBorder)

            // 3. Manual Tap-to-sync + fast Undo
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onTapSync,
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp),
                ) {
                    Text("MARCAR BATIDA (TAP)")
                }
                OutlinedButton(
                    onClick = onUndoTapSync,
                    enabled = canUndoTap,
                    modifier = Modifier.height(54.dp),
                ) {
                    Text("Desfazer")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
