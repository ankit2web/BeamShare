package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.chat.ChatMessage
import com.example.chat.ChatSkin
import com.example.transfer.FormatUtils
import com.example.transfer.MediaCategory
import com.example.transfer.ShareableItem
import com.example.transfer.TransferDirection
import com.example.transfer.TransferItem
import com.example.transfer.TransferStatus
import com.example.ui.MediaLibraryState
import com.example.ui.screens.chat.ChatTabScreen
import com.example.webrtc.PeerRole
import com.example.webrtc.WebRtcConnectionState
import kotlinx.coroutines.launch

private enum class ShareTab(val title: String, val tagKey: String) {
    CHAT("Chat", "chat"),
    IMAGES("Images", "images"),
    VIDEOS("Videos", "videos"),
    APKS("APKs", "apks"),
    DOCS("Docs", "docs"),
    AUDIO("Audio", "audio")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileSharingScreen(
    connectionState: WebRtcConnectionState,
    mediaState: MediaLibraryState,
    selectedItems: Map<String, ShareableItem>,
    transfers: List<TransferItem>,
    showTransfersSheet: Boolean,
    chatMessages: List<ChatMessage> = emptyList(),
    chatSkin: ChatSkin = ChatSkin.BEAMDROP_NATIVE,
    unreadChatCount: Int = 0,
    isPeerTyping: Boolean = false,
    replyingToMessage: ChatMessage? = null,
    clearChatOnDisconnect: Boolean = true,
    onSelectChatSkin: (ChatSkin) -> Unit = {},
    onToggleClearChatOnDisconnect: (Boolean) -> Unit = {},
    onClearChatNow: () -> Unit = {},
    onChatTabVisibilityChanged: (Boolean) -> Unit = {},
    onChatInputChanged: (String) -> Unit = {},
    onSendChatMessage: (String) -> Unit = {},
    onSetReplyingToMessage: (ChatMessage?) -> Unit = {},
    onChatAttachFiles: (List<Uri>) -> Unit = {},
    onToggleItem: (ShareableItem) -> Unit,
    onClearSelection: () -> Unit,
    onSendSelected: () -> Unit,
    onRefreshMedia: () -> Unit,
    onSystemFilesPicked: (List<Uri>, MediaCategory) -> Unit,
    onSetTransfersSheetVisible: (Boolean) -> Unit,
    onClearCompletedTransfers: () -> Unit,
    onDisconnect: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val tabs = ShareTab.entries
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })

    var showDisconnectConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState.currentPage) {
        onChatTabVisibilityChanged(tabs[pagerState.currentPage] == ShareTab.CHAT)
    }
    DisposableEffect(Unit) {
        onDispose { onChatTabVisibilityChanged(false) }
    }

    BackHandler {
        showDisconnectConfirm = true
    }

    // Track Android 13+ / Android 12- media permissions
    val requiredMediaPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    var permissionVersion by remember { mutableStateOf(0) }

    fun hasPerm(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    val hasImagesPerm = remember(permissionVersion) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPerm(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            hasPerm(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
    val hasVideosPerm = remember(permissionVersion) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPerm(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            hasPerm(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
    val hasAudioPerm = remember(permissionVersion) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPerm(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            hasPerm(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionVersion++
        onRefreshMedia()
    }

    LaunchedEffect(Unit) {
        if (!hasImagesPerm || !hasVideosPerm || !hasAudioPerm) {
            mediaPermissionLauncher.launch(requiredMediaPermissions)
        }
    }

    // Scoped Storage Document Picker (Docs / APKs / Audio)
    var pendingPickCategory by remember { mutableStateOf(MediaCategory.DOCS) }
    val openMultipleDocumentsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            onSystemFilesPicked(uris, pendingPickCategory)
        }
    }

    // Zero-Permission Photo Picker fallback for Images & Videos
    val pickVisualMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            onSystemFilesPicked(uris, pendingPickCategory)
        }
    }

    // Chat Paperclip / '+' File Attachment Picker
    val chatAttachLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            onChatAttachFiles(uris)
        }
    }

    val selectedCount by remember(selectedItems) { derivedStateOf { selectedItems.size } }
    val selectedTotalBytes by remember(selectedItems) {
        derivedStateOf { selectedItems.values.sumOf { it.sizeBytes } }
    }
    val activeTransferCount by remember(transfers) {
        derivedStateOf {
            transfers.count { it.status == TransferStatus.IN_PROGRESS || it.status == TransferStatus.QUEUED }
        }
    }

    val connectedInfo = connectionState as? WebRtcConnectionState.Connected
    val isConnected = connectedInfo != null
    val fingerprint = connectedInfo?.safetyFingerprint ?: "----"
    val roleLabel = when (connectedInfo?.role) {
        PeerRole.HOST -> "HOST"
        PeerRole.JOINER -> "PEER"
        else -> "P2P"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // 1. Connection Status Banner
            ConnectionStatusBanner(
                isConnected = isConnected,
                roleLabel = roleLabel,
                safetyFingerprint = fingerprint,
                activeTransferCount = activeTransferCount,
                totalTransferCount = transfers.size,
                onRefresh = onRefreshMedia,
                onOpenTransfers = { onSetTransfersSheetVisible(true) },
                onDisconnect = { showDisconnectConfirm = true }
            )

            // 2. Compact Real-Time Active Transfer Strip (when transfers are running)
            val activeTransfers = remember(transfers) {
                transfers.filter { it.status == TransferStatus.IN_PROGRESS }
            }
            val currentActiveLead = activeTransfers.firstOrNull()
            var lastActiveLead by remember { mutableStateOf<TransferItem?>(null) }
            if (currentActiveLead != null) {
                lastActiveLead = currentActiveLead
            }
            AnimatedVisibility(visible = currentActiveLead != null) {
                val displayLead = currentActiveLead ?: lastActiveLead
                if (displayLead != null) {
                    ActiveTransferCompactStrip(
                        lead = displayLead,
                        onClick = { onSetTransfersSheetVisible(true) }
                    )
                }
            }

            // 3. Dedicated 6-Tab PrimaryScrollableTabRow (Chat + 5 Media Categories)
            PrimaryScrollableTabRow(
                selectedTabIndex = pagerState.currentPage,
                edgePadding = 12.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selected = pagerState.currentPage == index
                    val showChatBadge = tab == ShareTab.CHAT && unreadChatCount > 0 && !selected
                    Tab(
                        selected = selected,
                        onClick = {
                            coroutineScope.launch { pagerState.animateScrollToPage(index) }
                        },
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = tab.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (showChatBadge) {
                                    Badge(
                                        containerColor = MaterialTheme.colorScheme.tertiary,
                                        contentColor = MaterialTheme.colorScheme.onTertiary,
                                        modifier = Modifier.testTag("chat_tab_unread_badge")
                                    ) {
                                        Text(
                                            text = if (unreadChatCount > 99) "99+" else "$unreadChatCount"
                                        )
                                    }
                                }
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = shareTabIcon(tab),
                                contentDescription = tab.title,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        modifier = Modifier.testTag("tab_${tab.tagKey}")
                    )
                }
            }

            // 4. HorizontalPager for Chat + 5 Media Categories
            val pagerBottomPad = PaddingValues(
                bottom = if (selectedCount > 0) 112.dp else 24.dp
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) { page ->
                when (tabs[page]) {
                    ShareTab.CHAT -> ChatTabScreen(
                        messages = chatMessages,
                        transfers = transfers,
                        chatSkin = chatSkin,
                        isPeerTyping = isPeerTyping,
                        replyingTo = replyingToMessage,
                        safetyFingerprint = fingerprint,
                        isConnected = isConnected,
                        clearChatOnDisconnect = clearChatOnDisconnect,
                        onSelectChatSkin = onSelectChatSkin,
                        onToggleClearOnDisconnect = onToggleClearChatOnDisconnect,
                        onClearChatNow = onClearChatNow,
                        onInputChanged = onChatInputChanged,
                        onSendMessage = onSendChatMessage,
                        onSetReplyingTo = onSetReplyingToMessage,
                        onAttachFilesClick = { chatAttachLauncher.launch(arrayOf("*/*")) },
                        onOpenTransfers = { onSetTransfersSheetVisible(true) }
                    )

                    ShareTab.IMAGES -> ImagesGridTab(
                        items = mediaState.images,
                        selectedIds = selectedItems.keys,
                        hasPermission = hasImagesPerm,
                        bottomPadding = pagerBottomPad,
                        onToggleItem = onToggleItem,
                        onRequestPermission = { mediaPermissionLauncher.launch(requiredMediaPermissions) },
                        onPickPhotosSystem = {
                            pendingPickCategory = MediaCategory.IMAGES
                            pickVisualMediaLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    )

                    ShareTab.VIDEOS -> VideosGridTab(
                        items = mediaState.videos,
                        selectedIds = selectedItems.keys,
                        hasPermission = hasVideosPerm,
                        bottomPadding = pagerBottomPad,
                        onToggleItem = onToggleItem,
                        onRequestPermission = { mediaPermissionLauncher.launch(requiredMediaPermissions) },
                        onPickVideosSystem = {
                            pendingPickCategory = MediaCategory.VIDEOS
                            pickVisualMediaLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        }
                    )

                    ShareTab.APKS -> ApksListTab(
                        items = mediaState.apks,
                        selectedIds = selectedItems.keys,
                        bottomPadding = pagerBottomPad,
                        onToggleItem = onToggleItem,
                        onBrowseApkFiles = {
                            pendingPickCategory = MediaCategory.APKS
                            openMultipleDocumentsLauncher.launch(
                                arrayOf("application/vnd.android.package-archive", "*/*")
                            )
                        }
                    )

                    ShareTab.DOCS -> DocsListTab(
                        items = mediaState.docs,
                        selectedIds = selectedItems.keys,
                        bottomPadding = pagerBottomPad,
                        onToggleItem = onToggleItem,
                        onBrowseStorage = {
                            pendingPickCategory = MediaCategory.DOCS
                            openMultipleDocumentsLauncher.launch(arrayOf("*/*"))
                        }
                    )

                    ShareTab.AUDIO -> AudioListTab(
                        items = mediaState.audio,
                        selectedIds = selectedItems.keys,
                        hasPermission = hasAudioPerm,
                        bottomPadding = pagerBottomPad,
                        onToggleItem = onToggleItem,
                        onRequestPermission = { mediaPermissionLauncher.launch(requiredMediaPermissions) },
                        onPickAudioSystem = {
                            pendingPickCategory = MediaCategory.AUDIO
                            openMultipleDocumentsLauncher.launch(arrayOf("audio/*"))
                        }
                    )
                }
            }
        }

        // 5. Floating Bottom Selection Bar (Multi-select across file tabs; hidden on Chat tab so it never covers input bar)
        val isOnChatTab = tabs[pagerState.currentPage] == ShareTab.CHAT
        AnimatedVisibility(
            visible = selectedCount > 0 && !isOnChatTab,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            FloatingSendBar(
                selectedCount = selectedCount,
                totalBytes = selectedTotalBytes,
                canSend = isConnected,
                onClear = onClearSelection,
                onSend = onSendSelected
            )
        }
    }

    // 6. Real-Time Upload & Download Progress Sheet
    if (showTransfersSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { onSetTransfersSheetVisible(false) },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            TransfersSheetContent(
                transfers = transfers,
                onClearCompleted = onClearCompletedTransfers
            )
        }
    }

    if (showDisconnectConfirm) {
        AlertDialog(
            onDismissRequest = { showDisconnectConfirm = false },
            title = { Text("End P2P Session?") },
            text = { Text("Disconnecting will close the encrypted WebRTC tunnel and stop any active transfers.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDisconnectConfirm = false
                        onDisconnect()
                    },
                    modifier = Modifier.testTag("confirm_disconnect_button")
                ) {
                    Text(stringResource(R.string.disconnect))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisconnectConfirm = false }) {
                    Text("Stay Connected")
                }
            }
        )
    }
}

@Composable
private fun ConnectionStatusBanner(
    isConnected: Boolean,
    roleLabel: String,
    safetyFingerprint: String,
    activeTransferCount: Int,
    totalTransferCount: Int,
    onRefresh: () -> Unit,
    onOpenTransfers: () -> Unit,
    onDisconnect: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(
                            if (isConnected) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                        )
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (isConnected) "P2P Connected ($roleLabel)" else "Disconnected",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "AES-256-GCM • $safetyFingerprint",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("refresh_media_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh media library",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = onOpenTransfers,
                    modifier = Modifier.testTag("open_transfers_button")
                ) {
                    BadgedBox(
                        badge = {
                            if (activeTransferCount > 0 || totalTransferCount > 0) {
                                Badge(
                                    containerColor = if (activeTransferCount > 0) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.secondary
                                    }
                                ) {
                                    Text(
                                        text = if (activeTransferCount > 0) "$activeTransferCount" else "$totalTransferCount"
                                    )
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapVert,
                            contentDescription = "View transfers",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                IconButton(
                    onClick = onDisconnect,
                    modifier = Modifier.testTag("disconnect_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LinkOff,
                        contentDescription = stringResource(R.string.disconnect),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveTransferCompactStrip(
    lead: TransferItem,
    onClick: () -> Unit
) {
    val isSending = lead.direction == TransferDirection.SENDING
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("active_transfer_strip")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (isSending) Icons.Rounded.Upload else Icons.Rounded.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "${if (isSending) "Sending" else "Receiving"} ${lead.fileName}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "${(lead.progress * 100).toInt()}% • ${FormatUtils.formatSpeed(lead.speedBytesPerSec)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            LinearProgressIndicator(
                progress = { lead.progress },
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )
        }
    }
}

@Composable
private fun FloatingSendBar(
    selectedCount: Int,
    totalBytes: Long,
    canSend: Boolean,
    onClear: () -> Unit,
    onSend: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
        shadowElevation = 10.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("floating_send_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.testTag("clear_selection_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.clear_selection),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column {
                    Text(
                        text = "$selectedCount item${if (selectedCount == 1) "" else "s"} selected",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = FormatUtils.formatBytes(totalBytes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Button(
                onClick = onSend,
                enabled = canSend,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("send_selected_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(stringResource(R.string.send_files))
            }
        }
    }
}

@Composable
private fun TransfersSheetContent(
    transfers: List<TransferItem>,
    onClearCompleted: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = stringResource(R.string.transfers_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Received files save directly to Downloads/P2PShare/",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (transfers.any { it.status == TransferStatus.COMPLETED || it.status == TransferStatus.FAILED }) {
                TextButton(onClick = onClearCompleted) {
                    Text("Clear Done")
                }
            }
        }

        if (transfers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 36.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No transfers yet. Select files from any tab and tap Send.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val uniqueTransfers = remember(transfers) { transfers.distinctBy { it.fileId } }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
            ) {
                items(uniqueTransfers, key = { it.fileId }) { item ->
                    TransferProgressCard(item = item)
                }
            }
        }
    }
}

@Composable
private fun TransferProgressCard(item: TransferItem) {
    val isSending = item.direction == TransferDirection.SENDING
    val statusColor = when (item.status) {
        TransferStatus.COMPLETED -> MaterialTheme.colorScheme.tertiary
        TransferStatus.FAILED, TransferStatus.CANCELLED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = when (item.status) {
                            TransferStatus.COMPLETED -> Icons.Rounded.CheckCircle
                            TransferStatus.FAILED -> Icons.Rounded.ErrorOutline
                            else -> if (isSending) Icons.Rounded.Upload else Icons.Rounded.Download
                        },
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Text(
                    text = "${(item.progress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor
                )
            }

            LinearProgressIndicator(
                progress = { item.progress },
                color = statusColor,
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${FormatUtils.formatBytes(item.transferredBytes)} / ${FormatUtils.formatBytes(item.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = when (item.status) {
                        TransferStatus.IN_PROGRESS -> "AES-GCM • ${FormatUtils.formatSpeed(item.speedBytesPerSec)}"
                        TransferStatus.QUEUED -> "Queued • AES-GCM"
                        TransferStatus.COMPLETED -> if (isSending) "Sent (Encrypted)" else stringResource(R.string.saved_to_downloads)
                        TransferStatus.FAILED -> item.errorMessage ?: "Failed"
                        TransferStatus.CANCELLED -> "Cancelled"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor
                )
            }
        }
    }
}

private fun shareTabIcon(tab: ShareTab): ImageVector = when (tab) {
    ShareTab.CHAT -> Icons.Rounded.ChatBubble
    ShareTab.IMAGES -> Icons.Rounded.Image
    ShareTab.VIDEOS -> Icons.Rounded.VideoLibrary
    ShareTab.APKS -> Icons.Rounded.Android
    ShareTab.DOCS -> Icons.Rounded.Description
    ShareTab.AUDIO -> Icons.Rounded.LibraryMusic
}
