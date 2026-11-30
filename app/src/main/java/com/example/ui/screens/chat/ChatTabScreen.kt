package com.example.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.chat.ChatMessage
import com.example.chat.ChatSkin
import com.example.transfer.TransferItem
import com.example.ui.theme.JetBrainsMonoFamily

@Composable
fun ChatTabScreen(
    messages: List<ChatMessage>,
    transfers: List<TransferItem>,
    chatSkin: ChatSkin,
    isPeerTyping: Boolean,
    replyingTo: ChatMessage?,
    safetyFingerprint: String,
    isConnected: Boolean,
    clearChatOnDisconnect: Boolean,
    onSelectChatSkin: (ChatSkin) -> Unit,
    onToggleClearOnDisconnect: (Boolean) -> Unit,
    onClearChatNow: () -> Unit,
    onInputChanged: (String) -> Unit,
    onSendMessage: (String) -> Unit,
    onSetReplyingTo: (ChatMessage?) -> Unit,
    onAttachFilesClick: () -> Unit,
    onOpenTransfers: () -> Unit
) {
    val tokens = remember(chatSkin) { chatSkin.tokens() }
    val listState = rememberLazyListState()
    var draftText by rememberSaveable { mutableStateOf("") }
    var skinMenuExpanded by remember { mutableStateOf(false) }

    val transfersById = remember(transfers) { transfers.associateBy { it.fileId } }
    val latestOutgoingId = remember(messages) { messages.lastOrNull { it.isFromMe }?.id }

    LaunchedEffect(messages.size, isPeerTyping, chatSkin) {
        val target = messages.size + (if (isPeerTyping) 1 else 0)
        if (target > 0) {
            listState.animateScrollToItem((target - 1).coerceAtLeast(0))
        }
    }

    fun submitDraft() {
        val trimmed = draftText.trim()
        if (trimmed.isEmpty() || !isConnected) return
        onSendMessage(trimmed)
        draftText = ""
        onInputChanged("")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.canvasBg)
            .imePadding()
            .testTag("chat_tab_root")
    ) {
        // 1. Skin-Morphed Chat Top Bar with Live Theme-Switcher Dropdown
        ChatTopBar(
            chatSkin = chatSkin,
            tokens = tokens,
            isPeerTyping = isPeerTyping,
            safetyFingerprint = safetyFingerprint,
            menuExpanded = skinMenuExpanded,
            clearChatOnDisconnect = clearChatOnDisconnect,
            onExpandMenu = { skinMenuExpanded = true },
            onDismissMenu = { skinMenuExpanded = false },
            onSelectSkin = { skin ->
                skinMenuExpanded = false
                onSelectChatSkin(skin)
            },
            onToggleClearOnDisconnect = onToggleClearOnDisconnect,
            onClearChatNow = {
                skinMenuExpanded = false
                onClearChatNow()
            }
        )

        // 2. Message Stream Canvas (with subtle geometric pattern for Classic Green)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (chatSkin == ChatSkin.CLASSIC_GREEN) {
                ClassicGreenWallpaperPattern(modifier = Modifier.fillMaxSize())
            }

            if (messages.isEmpty() && !isPeerTyping) {
                ChatEmptyPlaceholder(
                    chatSkin = chatSkin,
                    tokens = tokens,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(vertical = 10.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("chat_messages_list")
                ) {
                    itemsIndexed(
                        items = messages,
                        key = { _, item -> item.id }
                    ) { index, message ->
                        val currentDay = formatChatDayHeader(message.timestamp)
                        val prevDay = messages.getOrNull(index - 1)?.let { formatChatDayHeader(it.timestamp) }
                        if (index == 0 || currentDay != prevDay) {
                            ChatDateBadge(
                                label = currentDay,
                                skin = chatSkin,
                                tokens = tokens
                            )
                        }

                        SwipeToReplyMessageRow(
                            message = message,
                            skin = chatSkin,
                            tokens = tokens,
                            isLatestOutgoing = message.id == latestOutgoingId,
                            linkedTransfer = message.attachedFileId?.let { transfersById[it] },
                            onReply = { onSetReplyingTo(it) },
                            onOpenTransfers = onOpenTransfers
                        )
                    }

                    if (isPeerTyping) {
                        item(key = "peer_typing_row") {
                            PeerTypingFooterIndicator(
                                skin = chatSkin,
                                tokens = tokens
                            )
                        }
                    }
                }
            }
        }

        // 3. Swipe-to-Reply Quote Preview Banner
        AnimatedVisibility(visible = replyingTo != null) {
            val target = replyingTo
            if (target != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(tokens.topBarBg)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .testTag("chat_reply_preview_bar"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(34.dp)
                            .background(tokens.accent, RoundedCornerShape(2.dp))
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (target.isFromMe) "Replying to yourself" else "Replying to Peer",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.accent
                        )
                        Text(
                            text = target.text.ifBlank { target.attachedFileName ?: "Attachment" },
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.topBarTitle.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { onSetReplyingTo(null) },
                        modifier = Modifier.testTag("clear_reply_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Cancel reply",
                            tint = tokens.topBarSubtitle
                        )
                    }
                }
            }
        }

        // 4. Skin-Morphed Bottom Input Bar
        ChatInputBar(
            skin = chatSkin,
            tokens = tokens,
            draftText = draftText,
            enabled = isConnected,
            onDraftChanged = { updated ->
                draftText = updated
                onInputChanged(updated)
            },
            onSend = ::submitDraft,
            onAttachFiles = onAttachFilesClick
        )
    }
}

@Composable
private fun ChatTopBar(
    chatSkin: ChatSkin,
    tokens: ChatSkinTokens,
    isPeerTyping: Boolean,
    safetyFingerprint: String,
    menuExpanded: Boolean,
    clearChatOnDisconnect: Boolean,
    onExpandMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onSelectSkin: (ChatSkin) -> Unit,
    onToggleClearOnDisconnect: (Boolean) -> Unit,
    onClearChatNow: () -> Unit
) {
    Surface(
        color = tokens.topBarBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = tokens.accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (chatSkin == ChatSkin.GUILD_DARK) "# p2p-direct" else "Encrypted P2P Chat",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.topBarTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (isPeerTyping) {
                            "Peer is typing..."
                        } else {
                            "Direct WebRTC • $safetyFingerprint"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = if (chatSkin == ChatSkin.BEAMDROP_NATIVE) JetBrainsMonoFamily else null
                        ),
                        color = if (isPeerTyping) tokens.accent else tokens.topBarSubtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chat_header_subtitle")
                    )
                }

                // Live Theme-Switcher Dropdown Trigger
                Box {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = tokens.accent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, tokens.accent.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onExpandMenu)
                            .testTag("chat_skin_dropdown_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Palette,
                                contentDescription = "Switch chat theme",
                                tint = tokens.accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = chatSkin.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.topBarTitle,
                                maxLines = 1
                            )
                            Icon(
                                imageVector = Icons.Rounded.ArrowDropDown,
                                contentDescription = null,
                                tint = tokens.topBarTitle,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = onDismissMenu,
                        modifier = Modifier.testTag("chat_skin_dropdown_menu")
                    ) {
                        ChatSkin.entries.forEach { skinOption ->
                            val optionTokens = skinOption.tokens()
                            val selected = skinOption == chatSkin
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(optionTokens.previewDot)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = skinOption.displayName,
                                                style = MaterialTheme.typography.labelLarge
                                            )
                                            Text(
                                                text = skinOption.styleSubtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = "Selected",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                },
                                onClick = { onSelectSkin(skinOption) },
                                modifier = Modifier.testTag("chat_skin_option_${skinOption.name.lowercase()}")
                            )
                        }

                        HorizontalDivider()

                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Clear on disconnect",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Switch(
                                        checked = clearChatOnDisconnect,
                                        onCheckedChange = onToggleClearOnDisconnect
                                    )
                                }
                            },
                            onClick = { onToggleClearOnDisconnect(!clearChatOnDisconnect) }
                        )

                        DropdownMenuItem(
                            text = { Text("Clear chat history") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null
                                )
                            },
                            onClick = onClearChatNow,
                            modifier = Modifier.testTag("clear_chat_now_option")
                        )
                    }
                }
            }
            if (chatSkin == ChatSkin.CLEAN_PILL || chatSkin == ChatSkin.GUILD_DARK) {
                HorizontalDivider(color = Color(0xFF262629), thickness = 0.8.dp)
            }
        }
    }
}

@Composable
private fun ChatInputBar(
    skin: ChatSkin,
    tokens: ChatSkinTokens,
    draftText: String,
    enabled: Boolean,
    onDraftChanged: (String) -> Unit,
    onSend: () -> Unit,
    onAttachFiles: () -> Unit
) {
    val canSend = enabled && draftText.isNotBlank()

    Surface(
        color = tokens.inputBarBg,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
    ) {
        when (skin) {
            ChatSkin.CLASSIC_GREEN -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(26.dp))
                            .background(tokens.inputFieldBg)
                            .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChatDraftTextField(
                            value = draftText,
                            onValueChange = onDraftChanged,
                            placeholder = "Message",
                            tokens = tokens,
                            enabled = enabled,
                            onDone = onSend,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onAttachFiles,
                            enabled = enabled,
                            modifier = Modifier.testTag("chat_attach_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AttachFile,
                                contentDescription = "Attach file",
                                tint = tokens.inputPlaceholder
                            )
                        }
                    }

                    // Circular WhatsApp Emerald Send FAB
                    Surface(
                        shape = CircleShape,
                        color = if (canSend) tokens.accent else tokens.accent.copy(alpha = 0.45f),
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(enabled = canSend, onClick = onSend)
                            .testTag("chat_send_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send message",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            ChatSkin.OCEAN_BLUE -> {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = tokens.inputBorder, thickness = 0.8.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onAttachFiles,
                            enabled = enabled,
                            modifier = Modifier.testTag("chat_attach_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AttachFile,
                                contentDescription = "Attach file",
                                tint = tokens.inputPlaceholder
                            )
                        }
                        ChatDraftTextField(
                            value = draftText,
                            onValueChange = onDraftChanged,
                            placeholder = "Message",
                            tokens = tokens,
                            enabled = enabled,
                            onDone = onSend,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp)
                        )
                        IconButton(
                            onClick = onSend,
                            enabled = canSend,
                            modifier = Modifier.testTag("chat_send_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send message",
                                tint = if (canSend) tokens.accent else tokens.inputPlaceholder
                            )
                        }
                    }
                }
            }

            ChatSkin.GUILD_DARK -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(tokens.inputFieldBg)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Circular '+' attach button on left (Discord style)
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFB5BAC1))
                                .clickable(enabled = enabled, onClick = onAttachFiles)
                                .testTag("chat_attach_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "Attach file",
                                tint = Color(0xFF313338),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        ChatDraftTextField(
                            value = draftText,
                            onValueChange = onDraftChanged,
                            placeholder = "Message #p2p-direct",
                            tokens = tokens,
                            enabled = enabled,
                            onDone = onSend,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onSend,
                            enabled = canSend,
                            modifier = Modifier.testTag("chat_send_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send message",
                                tint = if (canSend) tokens.accent else tokens.inputPlaceholder
                            )
                        }
                    }
                }
            }

            ChatSkin.CLEAN_PILL -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF262629))
                            .clickable(enabled = enabled, onClick = onAttachFiles)
                            .testTag("chat_attach_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "Attach file",
                            tint = Color(0xFFAEAEB2),
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(24.dp))
                            .background(tokens.inputFieldBg)
                            .border(1.dp, tokens.inputBorder, RoundedCornerShape(24.dp))
                            .padding(start = 14.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChatDraftTextField(
                            value = draftText,
                            onValueChange = onDraftChanged,
                            placeholder = "iMessage • E2EE",
                            tokens = tokens,
                            enabled = enabled,
                            onDone = onSend,
                            modifier = Modifier.weight(1f)
                        )
                        // Embedded iMessage upward-arrow send button
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (canSend) tokens.accent else Color(0xFF3A3A3C))
                                .clickable(enabled = canSend, onClick = onSend)
                                .testTag("chat_send_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowUpward,
                                contentDescription = "Send message",
                                tint = Color.White,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }

            ChatSkin.BEAMDROP_NATIVE -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(tokens.inputFieldBg)
                            .border(1.dp, tokens.inputBorder, RoundedCornerShape(16.dp))
                            .padding(start = 6.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onAttachFiles,
                            enabled = enabled,
                            modifier = Modifier.testTag("chat_attach_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AttachFile,
                                contentDescription = "Attach file",
                                tint = tokens.accent
                            )
                        }
                        ChatDraftTextField(
                            value = draftText,
                            onValueChange = onDraftChanged,
                            placeholder = "Encrypted P2P message...",
                            tokens = tokens,
                            enabled = enabled,
                            onDone = onSend,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (canSend) tokens.accent else tokens.accent.copy(alpha = 0.3f),
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = canSend, onClick = onSend)
                            .testTag("chat_send_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send message",
                                tint = Color(0xFF071318),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatDraftTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    tokens: ChatSkinTokens,
    enabled: Boolean,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        maxLines = 4,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = tokens.inputText),
        cursorBrush = SolidColor(tokens.accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onDone() }),
        modifier = modifier
            .padding(vertical = 8.dp)
            .testTag("chat_message_input"),
        decorationBox = { innerTextField ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.inputPlaceholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                innerTextField()
            }
        }
    )
}

@Composable
private fun ChatEmptyPlaceholder(
    chatSkin: ChatSkin,
    tokens: ChatSkinTokens,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = tokens.accent.copy(alpha = 0.16f),
            modifier = Modifier.size(58.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(26.dp)
                )
            }
        }
        Text(
            text = "Zero-Server Encrypted Chat",
            style = MaterialTheme.typography.titleMedium,
            color = tokens.topBarTitle,
            textAlign = TextAlign.Center
        )
        Text(
            text = "Messages travel directly over your AES-256-GCM WebRTC DataChannel—even while files are transferring. Swipe right on any message to reply, or switch chat styles above.",
            style = MaterialTheme.typography.bodySmall,
            color = tokens.topBarSubtitle,
            textAlign = TextAlign.Center
        )
        Surface(
            shape = RoundedCornerShape(50),
            color = tokens.accent.copy(alpha = 0.14f)
        ) {
            Text(
                text = "Active Theme: ${chatSkin.displayName} (${chatSkin.styleSubtitle})",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.accent,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
    }
}
