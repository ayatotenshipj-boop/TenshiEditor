package com.tenshieditor.app.ui.projects

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenshieditor.app.media.DeviceVideoRepository
import com.tenshieditor.app.ui.create.NewProjectSheet
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiClipA
import com.tenshieditor.app.ui.theme.TenshiClipB
import com.tenshieditor.app.ui.theme.TenshiNumericStyle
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
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingDeleteProject by remember { mutableStateOf<ProjectCardUi?>(null) }

    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TenshiBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "TenshiEditor",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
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
        when {
            state.isLoading && state.projects.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            state.projects.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 32.dp, top = 24.dp, end = 32.dp, bottom = 92.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Visual WIS split-frame emblem
                        Column(
                            modifier = Modifier
                                .size(width = 64.dp, height = 84.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, TenshiBorder, RoundedCornerShape(12.dp))
                                .padding(4.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(TenshiClipA.copy(alpha = 0.34f)),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(TenshiClipB.copy(alpha = 0.34f)),
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Nenhum projeto WIS ainda",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "Crie sua primeira base sincronizada em 3:4 ou 4:5 com cortes travados na batida.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TenshiTextSecondary,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = { onEvent(ProjectsUiEvent.OpenCreateSheet) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Criar primeiro projeto")
                        }
                    }
                }
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 92.dp),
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
                            onDelete = { pendingDeleteProject = project },
                        )
                    }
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

    pendingDeleteProject?.let { toDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProject = null },
            title = { Text("Excluir projeto?") },
            text = {
                Text("Deseja excluir \"${toDelete.name}\"? Essa ação não pode ser desfeita.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onEvent(ProjectsUiEvent.DeleteProject(toDelete.id))
                        pendingDeleteProject = null
                    },
                ) {
                    Text("Excluir", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProject = null }) {
                    Text("Cancelar")
                }
            },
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
    val context = LocalContext.current
    var menuExpanded by remember { mutableStateOf(false) }
    val dateLabel = remember(project.updatedAtEpochMs) {
        SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(project.updatedAtEpochMs))
    }
    val thumbA by produceState<ImageBitmap?>(initialValue = null, key1 = project.previewClipAUri) {
        val uri = project.previewClipAUri
        value = if (uri != null) DeviceVideoRepository.loadThumbnailForUri(context, uri, maxEdgePx = 280) else null
    }
    val thumbB by produceState<ImageBitmap?>(initialValue = null, key1 = project.previewClipBUri) {
        val uri = project.previewClipBUri
        value = if (uri != null) DeviceVideoRepository.loadThumbnailForUri(context, uri, maxEdgePx = 280) else null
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
            val a = thumbA
            val b = thumbB
            when {
                a != null && b != null && !project.previewIsSingleClip -> {
                    // Real Top 50% / Bottom 50% video clip preview
                    Column(modifier = Modifier.fillMaxSize()) {
                        Image(
                            bitmap = a,
                            contentDescription = "Clip A",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                        HorizontalDivider(thickness = 1.dp, color = Color.Black.copy(alpha = 0.85f))
                        Image(
                            bitmap = b,
                            contentDescription = "Clip B",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }

                (a ?: b) != null -> {
                    Image(
                        bitmap = (a ?: b)!!,
                        contentDescription = project.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                else -> {
                    // Clean minimal placeholder when project has no clips yet
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(12.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .size(width = 36.dp, height = 46.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
                                .padding(3.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(TenshiClipA.copy(alpha = 0.25f)),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(TenshiClipB.copy(alpha = 0.25f)),
                            )
                        }
                        Text(
                            text = "Sem clipes",
                            style = MaterialTheme.typography.labelSmall,
                            color = TenshiTextSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Subtle corner badges only (format top-left, duration bottom-right)
            Text(
                text = project.aspectLabel,
                style = TenshiNumericStyle.copy(fontSize = 9.5.sp),
                color = Color.White.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
            if (project.durationLabel != "0:00") {
                Text(
                    text = project.durationLabel,
                    style = TenshiNumericStyle.copy(fontSize = 9.5.sp),
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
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
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = dateLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = TenshiTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
    var draft by rememberSaveable(initialName) { mutableStateOf(initialName) }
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
