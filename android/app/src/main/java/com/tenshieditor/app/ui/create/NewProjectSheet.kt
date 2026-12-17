package com.tenshieditor.app.ui.create

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.DeviceCapabilities
import com.tenshieditor.core.Fps
import com.tenshieditor.core.VideoCodec

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewProjectSheet(
    capabilities: DeviceCapabilities,
    defaultCodec: VideoCodec,
    onDismiss: () -> Unit,
    onConfirm: (name: String, aspectRatio: AspectRatio, fps: Fps, codec: VideoCodec) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var projectName by rememberSaveable { mutableStateOf("") }
    var aspectRatio by remember { mutableStateOf(AspectRatio.RATIO3X4) }
    var fps by remember { mutableStateOf(Fps.FPS60) }
    var codec by remember(defaultCodec, capabilities) {
        mutableStateOf(
            if (defaultCodec == VideoCodec.AV1 && !capabilities.hasHwAv1) {
                VideoCodec.H264
            } else {
                defaultCodec
            }
        )
    }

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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Novo Projeto WIS", style = MaterialTheme.typography.titleLarge)

            OutlinedTextField(
                value = projectName,
                onValueChange = { projectName = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Nome do projeto (opcional)") },
                placeholder = { Text("Ex.: Goku vs Saitama") },
            )

            Text("Proporção", style = MaterialTheme.typography.labelMedium, color = TenshiTextSecondary)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = aspectRatio == AspectRatio.RATIO3X4,
                    onClick = { aspectRatio = AspectRatio.RATIO3X4 },
                    label = { Text("3:4 (1080×1440) • Padrão") },
                )
                FilterChip(
                    selected = aspectRatio == AspectRatio.RATIO4X5,
                    onClick = { aspectRatio = AspectRatio.RATIO4X5 },
                    label = { Text("4:5 (1080×1350)") },
                )
            }

            Text("FPS", style = MaterialTheme.typography.labelMedium, color = TenshiTextSecondary)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = fps == Fps.FPS30,
                    onClick = { fps = Fps.FPS30 },
                    label = { Text("30 FPS") },
                )
                FilterChip(
                    selected = fps == Fps.FPS60,
                    onClick = { fps = Fps.FPS60 },
                    label = { Text("60 FPS") },
                )
            }

            Text("Codec de saída", style = MaterialTheme.typography.labelMedium, color = TenshiTextSecondary)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = codec == VideoCodec.H264,
                    onClick = { codec = VideoCodec.H264 },
                    label = { Text("H.264") },
                )
                FilterChip(
                    selected = codec == VideoCodec.HEVC,
                    onClick = { codec = VideoCodec.HEVC },
                    label = { Text("HEVC") },
                )
                if (capabilities.hasHwAv1) {
                    FilterChip(
                        selected = codec == VideoCodec.AV1,
                        onClick = { codec = VideoCodec.AV1 },
                        label = { Text("AV1 (HW)") },
                    )
                }
            }

            if (codec == VideoCodec.AV1) {
                Text(
                    text = "Aviso: alguns editores externos ainda possuem suporte limitado a AV1.",
                    style = MaterialTheme.typography.labelMedium,
                    color = TenshiTextSecondary,
                )
            }

            Button(
                onClick = { onConfirm(projectName, aspectRatio, fps, codec) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Criar projeto")
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
