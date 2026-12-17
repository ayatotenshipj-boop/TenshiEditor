package com.tenshieditor.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenshieditor.app.data.AnimationPreference
import com.tenshieditor.app.data.CacheLimitPreset
import com.tenshieditor.app.data.PreviewQuality
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.core.ExportProfile
import com.tenshieditor.core.VideoCodec

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.onEvent(SettingsUiEvent.RefreshStorage)
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is SettingsUiEffect.CopyTextToClipboard -> {
                    val clipboard =
                        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText(effect.label, effect.content))
                }
                is SettingsUiEffect.OpenExternalUrl -> onOpenReleaseUrl(effect.url)
                is SettingsUiEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
            }
        }
    }

    SettingsScreenContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onEvent = viewModel::onEvent,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreenContent(
    state: SettingsUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onEvent: (SettingsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmClearCache by remember { mutableStateOf(false) }

    if (confirmClearCache) {
        AlertDialog(
            onDismissRequest = { confirmClearCache = false },
            title = { Text("Limpar cache agora?") },
            text = {
                Text(
                    "Remove proxies de preview (${formatBytes(state.cacheUsage.previewProxiesBytes)}), " +
                        "waveforms e temporários. Seus projetos e clipes originais nunca são apagados.",
                    color = TenshiTextSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearCache = false
                        onEvent(SettingsUiEvent.ClearCache)
                    },
                ) {
                    Text("Limpar cache")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearCache = false }) {
                    Text("Cancelar")
                }
            },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TenshiBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Configurações",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = TenshiBackground),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Voltar",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SectionTitle("Renderização e Codecs")

            Text("Codec padrão", style = MaterialTheme.typography.bodyMedium)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = state.settings.defaultCodec == VideoCodec.H264,
                    onClick = { onEvent(SettingsUiEvent.SetDefaultCodec(VideoCodec.H264)) },
                    label = { Text("H.264") },
                )
                FilterChip(
                    selected = state.settings.defaultCodec == VideoCodec.HEVC,
                    onClick = { onEvent(SettingsUiEvent.SetDefaultCodec(VideoCodec.HEVC)) },
                    label = { Text("HEVC") },
                )
                if (state.capabilities.hasHwAv1) {
                    FilterChip(
                        selected = state.settings.defaultCodec == VideoCodec.AV1,
                        onClick = { onEvent(SettingsUiEvent.SetDefaultCodec(VideoCodec.AV1)) },
                        label = { Text("AV1 (HW)") },
                    )
                }
            }

            Text("Qualidade do Preview (Proxy 30fps)", style = MaterialTheme.typography.bodyMedium)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = state.settings.previewQuality == PreviewQuality.LIGHT_540P,
                    onClick = { onEvent(SettingsUiEvent.SetPreviewQuality(PreviewQuality.LIGHT_540P)) },
                    label = { Text("Ultra leve 360p") },
                )
                FilterChip(
                    selected = state.settings.previewQuality == PreviewQuality.AUTO,
                    onClick = { onEvent(SettingsUiEvent.SetPreviewQuality(PreviewQuality.AUTO)) },
                    label = { Text("Fluido 480p") },
                )
                FilterChip(
                    selected = state.settings.previewQuality == PreviewQuality.SHARP,
                    onClick = { onEvent(SettingsUiEvent.SetPreviewQuality(PreviewQuality.SHARP)) },
                    label = { Text("Nítido 720p") },
                )
            }

            Text("Perfil de exportação para reedição", style = MaterialTheme.typography.bodyMedium)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = state.settings.exportProfile == ExportProfile.COMPACT,
                    onClick = { onEvent(SettingsUiEvent.SetExportProfile(ExportProfile.COMPACT)) },
                    label = { Text("Compacto") },
                )
                FilterChip(
                    selected = state.settings.exportProfile == ExportProfile.SMOOTH_EDITING,
                    onClick = { onEvent(SettingsUiEvent.SetExportProfile(ExportProfile.SMOOTH_EDITING)) },
                    label = { Text("Fluido para editores") },
                )
            }

            ToggleRow(
                title = "Modo de compatibilidade de hardware",
                subtitle = "HW ativo (H.264: ${yesNo(state.capabilities.hasHwH264)}, HEVC: ${yesNo(state.capabilities.hasHwHevc)})",
                checked = state.settings.hardwareCompatibilityMode,
                onCheckedChange = { onEvent(SettingsUiEvent.SetHardwareCompatMode(it)) },
            )

            HorizontalDivider(color = TenshiBorder)
            SectionTitle("Interface e Animações")

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = state.settings.animationPreference == AnimationPreference.FULL,
                    onClick = { onEvent(SettingsUiEvent.SetAnimationPreference(AnimationPreference.FULL)) },
                    label = { Text("Completas") },
                )
                FilterChip(
                    selected = state.settings.animationPreference == AnimationPreference.REDUCED,
                    onClick = { onEvent(SettingsUiEvent.SetAnimationPreference(AnimationPreference.REDUCED)) },
                    label = { Text("Reduzidas") },
                )
                FilterChip(
                    selected = state.settings.animationPreference == AnimationPreference.OFF,
                    onClick = { onEvent(SettingsUiEvent.SetAnimationPreference(AnimationPreference.OFF)) },
                    label = { Text("Desligadas") },
                )
            }

            ToggleRow(
                title = "Resposta tátil (vibração)",
                subtitle = "Vibra ao travar cortes na batida e no tap-to-sync.",
                checked = state.settings.hapticFeedbackEnabled,
                onCheckedChange = { onEvent(SettingsUiEvent.SetHapticEnabled(it)) },
            )

            HorizontalDivider(color = TenshiBorder)
            SectionTitle("Armazenamento e Cache")

            Text(
                text = "Miniaturas/Waveforms: ${formatBytes(state.cacheUsage.waveformsAndThumbnailsBytes)}",
                style = MaterialTheme.typography.bodyMedium,
                color = TenshiTextSecondary,
            )
            Text(
                text = "Proxies de preview: ${formatBytes(state.cacheUsage.previewProxiesBytes)}",
                style = MaterialTheme.typography.bodyMedium,
                color = TenshiTextSecondary,
            )
            Text(
                text = "Temporários de exportação: ${formatBytes(state.cacheUsage.exportTempsBytes)}",
                style = MaterialTheme.typography.bodyMedium,
                color = TenshiTextSecondary,
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CacheLimitPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = state.settings.cacheLimit == preset,
                        onClick = { onEvent(SettingsUiEvent.SetCacheLimit(preset)) },
                        label = { Text(preset.label) },
                    )
                }
            }

            OutlinedButton(
                onClick = { confirmClearCache = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Limpar cache (nunca apaga projetos)")
            }

            HorizontalDivider(color = TenshiBorder)
            SectionTitle("Atualização e Sistema")

            Text(
                text = "Versão atual: v${state.appVersion} · GitHub Releases",
                style = TenshiMonoStyle,
                color = TenshiTextSecondary,
            )

            if (state.isCheckingUpdate) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            state.updateStatusMessage?.let { msg ->
                Text(text = msg, style = MaterialTheme.typography.bodyMedium)
            }

            Button(
                onClick = {
                    if (state.availableUpdate != null) {
                        onEvent(SettingsUiEvent.OpenReleasePage)
                    } else {
                        onEvent(SettingsUiEvent.CheckUpdate)
                    }
                },
                enabled = !state.isCheckingUpdate,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    if (state.availableUpdate != null) {
                        "Abrir Release v${state.availableUpdate.version} no GitHub"
                    } else {
                        "Verificar atualização"
                    }
                )
            }

            OutlinedButton(
                onClick = { onEvent(SettingsUiEvent.CopyDiagnostics) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Copiar diagnóstico mínimo")
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = TenshiTextSecondary,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

private fun yesNo(flag: Boolean): String = if (flag) "Sim" else "Não"

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L * 1024L) {
        return "${bytes / 1024L} KB"
    }
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        "%.2f GB".format(mb / 1024.0)
    } else {
        "%.1f MB".format(mb)
    }
}
