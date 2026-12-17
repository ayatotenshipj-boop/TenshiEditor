package com.tenshieditor.app.ui.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenshieditor.app.ui.create.NewProjectSheet
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProjectsRoute(
    viewModel: ProjectsViewModel,
    onNavigateToEditor: (String) -> Unit,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.onEvent(ProjectsUiEvent.Refresh)
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is ProjectsUiEffect.NavigateToEditor -> onNavigateToEditor(effect.projectId)
                ProjectsUiEffect.NavigateToSettings -> onNavigateToSettings()
            }
        }
    }

    ProjectsScreenContent(
        state = state,
        onEvent = viewModel::onEvent,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreenContent(
    state: ProjectsUiState,
    onEvent: (ProjectsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TenshiBackground,
        topBar = {
            TopAppBar(
                title = { Text("TenshiEditor", style = MaterialTheme.typography.titleLarge) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = TenshiBackground),
                actions = {
                    IconButton(onClick = { onEvent(ProjectsUiEvent.OpenSettings) }) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Configurações",
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { onEvent(ProjectsUiEvent.OpenCreateSheet) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(imageVector = Icons.Default.Add, contentDescription = "Novo projeto")
            }
        },
    ) { innerPadding ->
        if (state.projects.isEmpty() && !state.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Nenhum projeto WIS ainda",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Toque em + para criar uma base sincronizada em 3:4 ou 4:5.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TenshiTextSecondary,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    items = state.projects,
                    key = { it.id },
                    contentType = { "project_card" },
                ) { project ->
                    ProjectCard(
                        project = project,
                        onOpen = { onEvent(ProjectsUiEvent.OpenProject(project.id)) },
                        onRename = { onEvent(ProjectsUiEvent.RequestRename(project.id)) },
                        onDuplicate = { onEvent(ProjectsUiEvent.DuplicateProject(project.id)) },
                        onDelete = { onEvent(ProjectsUiEvent.DeleteProject(project.id)) },
                    )
                }
            }
        }
    }

    if (state.isCreateSheetOpen) {
        NewProjectSheet(
            capabilities = state.deviceCapabilities,
            defaultCodec = state.defaultCodec,
            onDismiss = { onEvent(ProjectsUiEvent.DismissCreateSheet) },
            onConfirm = { name, aspect, fps, codec ->
                onEvent(ProjectsUiEvent.CreateProject(name, aspect, fps, codec))
            },
        )
    }

    val renamingId = state.renamingProjectId
    if (renamingId != null) {
        val currentName = state.projects.firstOrNull { it.id == renamingId }?.name.orEmpty()
        RenameProjectDialog(
            initialName = currentName,
            onDismiss = { onEvent(ProjectsUiEvent.DismissRename) },
            onConfirm = { newName -> onEvent(ProjectsUiEvent.ConfirmRename(renamingId, newName)) },
        )
    }
}

@Composable
private fun ProjectCard(
    project: ProjectCardUi,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val dateLabel = remember(project.updatedAtEpochMs) {
        SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(project.updatedAtEpochMs))
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(TenshiSurface)
            .border(1.dp, TenshiBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onOpen)
            .padding(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(if (project.aspectLabel == "3:4") 0.75f else 0.8f)
                .clip(RoundedCornerShape(10.dp))
                .background(TenshiSurfaceElevated),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "${project.aspectLabel} • ${project.fpsLabel}",
                    style = MaterialTheme.typography.labelMedium,
                    color = TenshiTextSecondary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${project.boxCount} Caixas • ${project.durationLabel}",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = project.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                )
                Text(
                    text = dateLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = TenshiTextSecondary,
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Ações do projeto",
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Renomear") },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicar") },
                        onClick = {
                            menuExpanded = false
                            onDuplicate()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Excluir", color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RenameProjectDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Renomear projeto") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                label = { Text("Nome do projeto") },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draft) }) {
                Text("Salvar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        },
    )
}
