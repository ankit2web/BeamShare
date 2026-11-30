package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.example.R
import com.example.transfer.FormatUtils
import com.example.transfer.ShareableItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ImagesGridTab(
    items: List<ShareableItem>,
    selectedIds: Set<String>,
    hasPermission: Boolean,
    bottomPadding: PaddingValues,
    onToggleItem: (ShareableItem) -> Unit,
    onRequestPermission: () -> Unit,
    onPickPhotosSystem: () -> Unit
) {
    if (!hasPermission && items.isEmpty()) {
        PermissionOrEmptyPlaceholder(
            icon = Icons.Rounded.Image,
            title = "Access Your Photos",
            description = "Grant media access to browse images directly, or pick photos using the zero-permission Android Photo Picker.",
            primaryLabel = stringResource(R.string.grant_permission),
            onPrimaryClick = onRequestPermission,
            secondaryLabel = stringResource(R.string.pick_via_system),
            onSecondaryClick = onPickPhotosSystem
        )
        return
    }

    if (items.isEmpty()) {
        PermissionOrEmptyPlaceholder(
            icon = Icons.Rounded.Image,
            title = "No Images Found",
            description = "Images on your device will appear here. You can also pick photos from any folder.",
            primaryLabel = stringResource(R.string.pick_via_system),
            onPrimaryClick = onPickPhotosSystem
        )
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 108.dp),
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = 12.dp,
            bottom = bottomPadding.calculateBottomPadding() + 12.dp
        ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("images_grid")
    ) {
        items(items, key = { it.id }) { item ->
            val selected = selectedIds.contains(item.id)
            MediaThumbnailTile(
                item = item,
                isVideo = false,
                selected = selected,
                videoImageLoader = null,
                onClick = { onToggleItem(item) }
            )
        }
    }
}

@Composable
fun VideosGridTab(
    items: List<ShareableItem>,
    selectedIds: Set<String>,
    hasPermission: Boolean,
    bottomPadding: PaddingValues,
    onToggleItem: (ShareableItem) -> Unit,
    onRequestPermission: () -> Unit,
    onPickVideosSystem: () -> Unit
) {
    if (!hasPermission && items.isEmpty()) {
        PermissionOrEmptyPlaceholder(
            icon = Icons.Rounded.VideoLibrary,
            title = "Access Your Videos",
            description = "Grant video permission to browse clips with thumbnails, or choose videos using the Android Photo Picker.",
            primaryLabel = stringResource(R.string.grant_permission),
            onPrimaryClick = onRequestPermission,
            secondaryLabel = stringResource(R.string.pick_via_system),
            onSecondaryClick = onPickVideosSystem
        )
        return
    }

    if (items.isEmpty()) {
        PermissionOrEmptyPlaceholder(
            icon = Icons.Rounded.VideoLibrary,
            title = "No Videos Found",
            description = "Recorded and saved videos appear here. You can also select videos directly via the system picker.",
            primaryLabel = stringResource(R.string.pick_via_system),
            onPrimaryClick = onPickVideosSystem
        )
        return
    }

    val context = LocalContext.current
    val videoLoader = remember(context) {
        ImageLoader.Builder(context)
            .components {
                add(VideoFrameDecoder.Factory())
            }
            .crossfade(true)
            .build()
    }
    DisposableEffect(videoLoader) {
        onDispose { videoLoader.shutdown() }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 108.dp),
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = 12.dp,
            bottom = bottomPadding.calculateBottomPadding() + 12.dp
        ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("videos_grid")
    ) {
        items(items, key = { it.id }) { item ->
            val selected = selectedIds.contains(item.id)
            MediaThumbnailTile(
                item = item,
                isVideo = true,
                selected = selected,
                videoImageLoader = videoLoader,
                onClick = { onToggleItem(item) }
            )
        }
    }
}

@Composable
private fun MediaThumbnailTile(
    item: ShareableItem,
    isVideo: Boolean,
    selected: Boolean,
    videoImageLoader: ImageLoader?,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val borderColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        label = "tileBorder"
    )

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(
                width = if (selected) 3.dp else 0.dp,
                color = borderColor,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .testTag("media_tile_${item.id}")
    ) {
        val request = remember(item.uri, isVideo) {
            ImageRequest.Builder(context)
                .data(item.uri)
                .crossfade(true)
                .apply {
                    if (isVideo) {
                        videoFrameMillis(1000L)
                    }
                }
                .build()
        }

        if (videoImageLoader != null) {
            AsyncImage(
                model = request,
                imageLoader = videoImageLoader,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            AsyncImage(
                model = request,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
            )
        }

        // Top-right selection circle
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(7.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(
                    if (selected) MaterialTheme.colorScheme.primary else Color(0x88070D19)
                )
                .border(1.5.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        // Bottom-left duration pill for Videos, or file size badge
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = Color(0xBF070D19),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(6.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (isVideo) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = FormatUtils.formatDuration(item.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                } else {
                    Text(
                        text = FormatUtils.formatBytes(item.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
fun ApksListTab(
    items: List<ShareableItem>,
    selectedIds: Set<String>,
    bottomPadding: PaddingValues,
    onToggleItem: (ShareableItem) -> Unit,
    onBrowseApkFiles: () -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = bottomPadding.calculateBottomPadding() + 12.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("apks_list")
    ) {
        item(key = "apk_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${items.size} Installed Apps & APKs",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(
                    onClick = onBrowseApkFiles,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("browse_apks_button")
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Pick .apk", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        if (items.isEmpty()) {
            item(key = "apk_empty") {
                PermissionOrEmptyPlaceholder(
                    icon = Icons.Rounded.Android,
                    title = "No Apps or APKs Found",
                    description = "Tap Pick .apk above to share an APK file from storage.",
                    primaryLabel = stringResource(R.string.browse_storage),
                    onPrimaryClick = onBrowseApkFiles
                )
            }
        } else {
            items(items, key = { it.id }) { item ->
                val selected = selectedIds.contains(item.id)
                ApkRowCard(
                    item = item,
                    selected = selected,
                    onClick = { onToggleItem(item) }
                )
            }
        }
    }
}

@Composable
private fun ApkRowCard(
    item: ShareableItem,
    selected: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var appIconBitmap by remember(item.packageName) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(item.packageName) {
        val pkg = item.packageName ?: return@LaunchedEffect
        appIconBitmap = withContext(Dispatchers.IO) {
            try {
                val drawable = context.packageManager.getApplicationIcon(pkg)
                drawable.toBitmap(96, 96, Bitmap.Config.ARGB_8888).asImageBitmap()
            } catch (_: Exception) {
                null
            }
        }
    }

    SelectableFileRow(
        selected = selected,
        title = item.subtitle?.substringBefore(" • ") ?: item.name,
        subtitle = item.packageName ?: item.name,
        trailingMeta = FormatUtils.formatBytes(item.sizeBytes),
        leading = {
            val bmp = appIconBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = item.name,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Android,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        },
        testTag = "apk_row_${item.id}",
        onClick = onClick
    )
}

@Composable
fun DocsListTab(
    items: List<ShareableItem>,
    selectedIds: Set<String>,
    bottomPadding: PaddingValues,
    onToggleItem: (ShareableItem) -> Unit,
    onBrowseStorage: () -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = bottomPadding.calculateBottomPadding() + 12.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("docs_list")
    ) {
        item(key = "browse_storage_banner") {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Scoped Storage Picker",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Pick PDFs, Docs, ZIPs or any file from Drive & Downloads",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.size(10.dp))
                    Button(
                        onClick = onBrowseStorage,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("browse_storage_button")
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(R.string.browse_storage))
                    }
                }
            }
        }

        if (items.isEmpty()) {
            item(key = "docs_empty") {
                PermissionOrEmptyPlaceholder(
                    icon = Icons.Rounded.Description,
                    title = "No Indexed Documents Yet",
                    description = "On Android 11+, use Browse Storage above to pick PDFs, Word docs, text files, or ZIP archives.",
                    primaryLabel = stringResource(R.string.browse_storage),
                    onPrimaryClick = onBrowseStorage
                )
            }
        } else {
            items(items, key = { it.id }) { item ->
                val selected = selectedIds.contains(item.id)
                val ext = item.name.substringAfterLast('.', "DOC").uppercase().take(4)
                val badgeColor = when (ext) {
                    "PDF" -> Color(0xFFEF4444)
                    "ZIP", "RAR", "7Z" -> Color(0xFFF59E0B)
                    "DOC", "DOCX" -> Color(0xFF3B82F6)
                    "XLS", "XLSX", "CSV" -> Color(0xFF10B981)
                    else -> MaterialTheme.colorScheme.primary
                }
                SelectableFileRow(
                    selected = selected,
                    title = item.name,
                    subtitle = item.mimeType,
                    trailingMeta = FormatUtils.formatBytes(item.sizeBytes),
                    leading = {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(badgeColor.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = ext,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeColor
                            )
                        }
                    },
                    testTag = "doc_row_${item.id}",
                    onClick = { onToggleItem(item) }
                )
            }
        }
    }
}

@Composable
fun AudioListTab(
    items: List<ShareableItem>,
    selectedIds: Set<String>,
    hasPermission: Boolean,
    bottomPadding: PaddingValues,
    onToggleItem: (ShareableItem) -> Unit,
    onRequestPermission: () -> Unit,
    onPickAudioSystem: () -> Unit
) {
    if (!hasPermission && items.isEmpty()) {
        PermissionOrEmptyPlaceholder(
            icon = Icons.Rounded.LibraryMusic,
            title = "Access Your Audio & Music",
            description = "Grant audio permission to list music tracks, or pick audio files directly from storage.",
            primaryLabel = stringResource(R.string.grant_permission),
            onPrimaryClick = onRequestPermission,
            secondaryLabel = stringResource(R.string.browse_storage),
            onSecondaryClick = onPickAudioSystem
        )
        return
    }

    if (items.isEmpty()) {
        PermissionOrEmptyPlaceholder(
            icon = Icons.Rounded.LibraryMusic,
            title = "No Audio Files Found",
            description = "Music and voice recordings will appear here, or browse storage to pick any audio file.",
            primaryLabel = stringResource(R.string.browse_storage),
            onPrimaryClick = onPickAudioSystem
        )
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = bottomPadding.calculateBottomPadding() + 12.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("audio_list")
    ) {
        items(items, key = { it.id }) { item ->
            val selected = selectedIds.contains(item.id)
            val meta = buildString {
                if (item.durationMs != null && item.durationMs > 0L) {
                    append(FormatUtils.formatDuration(item.durationMs))
                    append(" • ")
                }
                append(FormatUtils.formatBytes(item.sizeBytes))
            }
            SelectableFileRow(
                selected = selected,
                title = item.name,
                subtitle = item.subtitle ?: "Audio",
                trailingMeta = meta,
                leading = {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AudioFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                },
                testTag = "audio_row_${item.id}",
                onClick = { onToggleItem(item) }
            )
        }
    }
}

@Composable
private fun SelectableFileRow(
    selected: Boolean,
    title: String,
    subtitle: String,
    trailingMeta: String,
    leading: @Composable () -> Unit,
    testTag: String,
    onClick: () -> Unit
) {
    val bgColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
        },
        label = "rowBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
        },
        label = "rowBorder"
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            leading()
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = trailingMeta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Checkbox(
                checked = selected,
                onCheckedChange = { onClick() }
            )
        }
    }
}

@Composable
private fun PermissionOrEmptyPlaceholder(
    icon: ImageVector,
    title: String,
    description: String,
    primaryLabel: String,
    onPrimaryClick: () -> Unit,
    secondaryLabel: String? = null,
    onSecondaryClick: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
            modifier = Modifier.size(68.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(18.dp))
        Button(
            onClick = onPrimaryClick,
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(primaryLabel)
        }
        if (secondaryLabel != null && onSecondaryClick != null) {
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onSecondaryClick,
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(secondaryLabel)
            }
        }
    }
}
