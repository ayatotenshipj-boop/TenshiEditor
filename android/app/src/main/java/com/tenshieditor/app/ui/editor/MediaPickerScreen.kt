package com.tenshieditor.app.ui.editor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.core.content.ContextCompat
import com.tenshieditor.app.media.DeviceVideoItem
import com.tenshieditor.app.media.DeviceVideoRepository
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiIcons
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextPrimary
import com.tenshieditor.app.ui.theme.TenshiTextSecondary

private const val ALBUM_ALL = "Todos os Vídeos"

/**
 * Fullscreen dark native media selector (Alight Motion style):
 * - Requests gallery read permission (`READ_MEDIA_VIDEO` / partial access on Android 14+ / `READ_EXTERNAL_STORAGE` <= 32).
 * - Album dropdown + 3-column thumbnail grid showing real resolution & duration.
 * - Highlighted `Importar da Galeria` button opening system Photo Picker / SAF directly.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaPickerScreen(
    targetHint: String,
    onBack: () -> Unit,
    onImportFromSystemGallery: () -> Unit,
    onVideoSelected: (uriString: String, displayName: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var hasGalleryAccess by remember { mutableStateOf(hasVideoReadAccess(context)) }
    var permissionRequestedOnce by rememberSaveable { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(hasGalleryAccess) }
    var videos by remember { mutableStateOf<List<DeviceVideoItem>>(emptyList()) }
    var selectedAlbum by rememberSaveable { mutableStateOf(ALBUM_ALL) }
    var albumMenuOpen by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasGalleryAccess = hasVideoReadAccess(context)
    }

    LaunchedEffect(Unit) {
        if (!hasGalleryAccess && !permissionRequestedOnce) {
            permissionRequestedOnce = true
            permissionLauncher.launch(requiredGalleryPermissions())
        }
    }

    LaunchedEffect(hasGalleryAccess) {
        if (hasGalleryAccess) {
            isLoading = true
            videos = DeviceVideoRepository.queryDeviceVideos(context)
            isLoading = false
        } else {
            videos = emptyList()
            isLoading = false
        }
    }

    val albums = remember(videos) {
        listOf(ALBUM_ALL) + videos.map { it.albumName }.distinct().sorted()
    }
    val filteredVideos = remember(videos, selectedAlbum) {
        if (selectedAlbum == ALBUM_ALL) videos else videos.filter { it.albumName == selectedAlbum }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TenshiBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = TenshiBackground),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Voltar",
                        )
                    }
                },
                title = {
                    Box {
                        Surface(
                            color = TenshiSurface,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .heightIn(min = 42.dp)
                                .border(1.dp, TenshiBorder, RoundedCornerShape(10.dp))
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { albumMenuOpen = true },
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
                                Text(
                                    text = "$selectedAlbum ▾",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TenshiTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = albumMenuOpen,
                            onDismissRequest = { albumMenuOpen = false },
                        ) {
                            albums.forEach { album ->
                                DropdownMenuItem(
                                    text = { Text(album, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = {
                                        selectedAlbum = album
                                        albumMenuOpen = false
                                    },
                                )
                            }
                        }
                    }
                },
                actions = {
                    Text(
                        text = "${filteredVideos.size} clipes",
                        style = TenshiMonoStyle,
                        color = TenshiTextSecondary,
                        modifier = Modifier.padding(end = 14.dp),
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Highlighted Import from Gallery button + target hint
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = TenshiAccent.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .border(1.dp, TenshiAccent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onImportFromSystemGallery),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = TenshiIcons.ExportUpload,
                            contentDescription = null,
                            tint = TenshiAccent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(
                            text = "Importar da Galeria",
                            style = MaterialTheme.typography.labelLarge,
                            color = TenshiAccent,
                        )
                    }
                }
                Text(
                    text = targetHint,
                    style = TenshiMonoStyle,
                    color = TenshiTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            when {
                !hasGalleryAccess -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = "Acesso à galeria desativado",
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "Permita acesso aos vídeos do aparelho para ver todos os álbuns aqui, ou toque em \"Importar da Galeria\" acima.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TenshiTextSecondary,
                                textAlign = TextAlign.Center,
                            )
                            Button(
                                onClick = { permissionLauncher.launch(requiredGalleryPermissions()) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Permitir acesso aos vídeos")
                            }
                        }
                    }
                }

                isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = TenshiAccent)
                    }
                }

                filteredVideos.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Nenhum vídeo encontrado neste álbum.\nUse \"Importar da Galeria\" acima para escolher um arquivo.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TenshiTextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 104.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = filteredVideos,
                            key = { it.id },
                            contentType = { "device_video" },
                        ) { item ->
                            MediaGridCard(
                                item = item,
                                onClick = { onVideoSelected(item.uri, item.displayName) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaGridCard(
    item: DeviceVideoItem,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, key1 = item.id) {
        value = DeviceVideoRepository.loadThumbnail(context, item)
    }

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(TenshiSurface)
            .border(1.dp, TenshiBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .background(TenshiSurfaceElevated),
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail!!,
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // Top-left resolution badge
            Text(
                text = item.resolutionLabel,
                style = TenshiMonoStyle.copy(fontSize = 9.sp),
                color = TenshiTextSecondary,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            // Bottom-right duration badge
            Text(
                text = item.durationLabel,
                style = TenshiMonoStyle.copy(fontSize = 9.5.sp),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        Text(
            text = item.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = TenshiTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
        )
    }
}

private fun requiredGalleryPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
    )
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun hasVideoReadAccess(context: Context): Boolean = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            ) == PackageManager.PERMISSION_GRANTED
    }
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) ==
            PackageManager.PERMISSION_GRANTED
    }
    else -> {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }
}
