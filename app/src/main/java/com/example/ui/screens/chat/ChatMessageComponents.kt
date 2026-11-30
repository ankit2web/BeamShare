package com.example.ui.screens.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ChatMessage
import com.example.chat.ChatSkin
import com.example.transfer.FormatUtils
import com.example.transfer.TransferItem
import com.example.transfer.TransferStatus
import com.example.ui.theme.JetBrainsMonoFamily
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Subtle geometric wallpaper pattern rendered behind messages in Classic Green (WhatsApp Style).
 */
@Composable
fun ClassicGreenWallpaperPattern(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val step = 46.dp.toPx()
        val diamond = 6.dp.toPx()
        val patternColor = Color(0x0DFFFFFF)
        val dotColor = Color(0x0A00A884)
        var y = 0f
        var row = 0
        while (y < size.height + step) {
            var x = if (row % 2 == 0) 0f else step / 2f
            while (x < size.width + step) {
                val path = Path().apply {
                    moveTo(x, y - diamond)
                    lineTo(x + diamond, y)
                    lineTo(x, y + diamond)
                    lineTo(x - diamond, y)
                    close()
                }
                drawPath(path, color = patternColor)
                drawCircle(
                    color = dotColor,
                    radius = 2.dp.toPx(),
                    center = Offset(x + step * 0.5f, y + step * 0.25f)
                )
                x += step
            }
            y += step
            row++
        }
    }
}

/**
 * Floating centered date pill (prominent in Telegram / WhatsApp / BeamDrop styles, minimal in iMessage).
 */
@Composable
fun ChatDateBadge(
    label: String,
    skin: ChatSkin,
    tokens: ChatSkinTokens
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        if (skin == ChatSkin.GUILD_DARK) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(Color(0xFF3F4147))
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.dateBadgeText,
                    modifier = Modifier.padding(horizontal = 10.dp)
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(Color(0xFF3F4147))
                )
            }
        } else {
            Surface(
                shape = RoundedCornerShape(50),
                color = tokens.dateBadgeBg,
                border = if (skin == ChatSkin.BEAMDROP_NATIVE) {
                    BorderStroke(0.75.dp, tokens.accent.copy(alpha = 0.35f))
                } else {
                    null
                }
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = if (skin == ChatSkin.BEAMDROP_NATIVE) JetBrainsMonoFamily else null
                    ),
                    color = tokens.dateBadgeText,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
    }
}

/**
 * Wraps any message row with horizontal Swipe-to-Reply + Long-Press Reply support.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SwipeToReplyMessageRow(
    message: ChatMessage,
    skin: ChatSkin,
    tokens: ChatSkinTokens,
    isLatestOutgoing: Boolean,
    linkedTransfer: TransferItem?,
    onReply: (ChatMessage) -> Unit,
    onOpenTransfers: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val density = LocalDensity.current
    val triggerPx = with(density) { 52.dp.toPx() }
    val maxDragPx = with(density) { 74.dp.toPx() }

    val draggableState = rememberDraggableState { delta ->
        val next = (offsetX.value + delta).coerceIn(0f, maxDragPx)
        scope.launch { offsetX.snapTo(next) }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .draggable(
                state = draggableState,
                orientation = Orientation.Horizontal,
                onDragStopped = {
                    val triggered = offsetX.value >= triggerPx
                    scope.launch {
                        offsetX.animateTo(0f, animationSpec = spring(dampingRatio = 0.7f))
                    }
                    if (triggered) {
                        onReply(message)
                    }
                }
            )
            .combinedClickable(
                onClick = {},
                onLongClick = { onReply(message) }
            )
            .testTag("chat_msg_row_${message.id}")
    ) {
        val replyRevealAlpha = (offsetX.value / triggerPx).coerceIn(0f, 1f)
        if (replyRevealAlpha > 0.05f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 12.dp)
                    .size(30.dp)
                    .alpha(replyRevealAlpha)
                    .clip(CircleShape)
                    .background(tokens.accent.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Reply,
                    contentDescription = "Reply",
                    tint = tokens.accent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
        ) {
            when (skin) {
                ChatSkin.CLASSIC_GREEN -> WhatsAppBubbleRow(
                    message = message,
                    tokens = tokens,
                    linkedTransfer = linkedTransfer,
                    onOpenTransfers = onOpenTransfers
                )
                ChatSkin.OCEAN_BLUE -> TelegramBubbleRow(
                    message = message,
                    tokens = tokens,
                    linkedTransfer = linkedTransfer,
                    onOpenTransfers = onOpenTransfers
                )
                ChatSkin.GUILD_DARK -> DiscordFlatRow(
                    message = message,
                    tokens = tokens,
                    linkedTransfer = linkedTransfer,
                    onOpenTransfers = onOpenTransfers
                )
                ChatSkin.CLEAN_PILL -> IMessageCapsuleRow(
                    message = message,
                    tokens = tokens,
                    isLatestOutgoing = isLatestOutgoing,
                    linkedTransfer = linkedTransfer,
                    onOpenTransfers = onOpenTransfers
                )
                ChatSkin.BEAMDROP_NATIVE -> BeamDropNativeRow(
                    message = message,
                    tokens = tokens,
                    linkedTransfer = linkedTransfer,
                    onOpenTransfers = onOpenTransfers
                )
            }
        }
    }
}

@Composable
private fun WhatsAppBubbleRow(
    message: ChatMessage,
    tokens: ChatSkinTokens,
    linkedTransfer: TransferItem?,
    onOpenTransfers: () -> Unit
) {
    val isMe = message.isFromMe
    val bubbleBg = if (isMe) tokens.sentBubbleBg else tokens.receivedBubbleBg
    val bubbleShape = if (isMe) {
        RoundedCornerShape(topStart = 12.dp, topEnd = 0.dp, bottomStart = 12.dp, bottomEnd = 12.dp)
    } else {
        RoundedCornerShape(topStart = 0.dp, topEnd = 12.dp, bottomStart = 12.dp, bottomEnd = 12.dp)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp),
        horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!isMe) {
            WhatsAppBubbleTail(color = bubbleBg, pointingLeft = true)
        }

        Column(
            modifier = Modifier
                .widthIn(min = 84.dp, max = 292.dp)
                .clip(bubbleShape)
                .background(bubbleBg)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (!message.replyToText.isNullOrBlank()) {
                QuotedReplyBox(
                    replyText = message.replyToText,
                    barColor = tokens.quoteBarColor,
                    bgColor = tokens.quoteBg,
                    textColor = tokens.sentText
                )
            }
            if (message.attachedFileId != null) {
                InlineChatFileCard(
                    fileName = message.attachedFileName ?: "Attachment",
                    fileSize = message.attachedFileSize ?: 0L,
                    transfer = linkedTransfer,
                    accent = tokens.accent,
                    cardBg = Color(0x2B000000),
                    textColor = tokens.sentText,
                    onClick = onOpenTransfers
                )
            }
            if (message.text.isNotBlank()) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isMe) tokens.sentText else tokens.receivedText
                )
            }
            Row(
                modifier = Modifier.align(Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = formatChatTime(message.timestamp),
                    fontSize = 10.sp,
                    color = if (isMe) tokens.timestampSent else tokens.timestampReceived
                )
                if (isMe) {
                    Icon(
                        imageVector = if (message.isRead || message.isDelivered) Icons.Rounded.DoneAll else Icons.Rounded.Done,
                        contentDescription = if (message.isRead) "Read" else "Delivered",
                        tint = if (message.isRead) tokens.readCheckColor else tokens.deliveredCheckColor,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        if (isMe) {
            WhatsAppBubbleTail(color = bubbleBg, pointingLeft = false)
        }
    }
}

@Composable
private fun WhatsAppBubbleTail(color: Color, pointingLeft: Boolean) {
    Canvas(modifier = Modifier.size(width = 8.dp, height = 12.dp)) {
        val path = Path().apply {
            if (pointingLeft) {
                moveTo(size.width, 0f)
                lineTo(0f, 0f)
                lineTo(size.width, size.height)
                close()
            } else {
                moveTo(0f, 0f)
                lineTo(size.width, 0f)
                lineTo(0f, size.height)
                close()
            }
        }
        drawPath(path, color = color)
    }
}

@Composable
private fun TelegramBubbleRow(
    message: ChatMessage,
    tokens: ChatSkinTokens,
    linkedTransfer: TransferItem?,
    onOpenTransfers: () -> Unit
) {
    val isMe = message.isFromMe
    val shape = if (isMe) {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 5.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 5.dp, bottomEnd = 18.dp)
    }
    val bubbleBrush = if (isMe) {
        Brush.linearGradient(listOf(tokens.sentBubbleBg, tokens.sentBubbleGradientEnd))
    } else {
        Brush.linearGradient(listOf(tokens.receivedBubbleBg, tokens.receivedBubbleBg))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp),
        horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 84.dp, max = 296.dp)
                .clip(shape)
                .background(bubbleBrush)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (!message.replyToText.isNullOrBlank()) {
                QuotedReplyBox(
                    replyText = message.replyToText,
                    barColor = tokens.quoteBarColor,
                    bgColor = tokens.quoteBg,
                    textColor = tokens.sentText
                )
            }
            if (message.attachedFileId != null) {
                InlineChatFileCard(
                    fileName = message.attachedFileName ?: "Attachment",
                    fileSize = message.attachedFileSize ?: 0L,
                    transfer = linkedTransfer,
                    accent = tokens.accent,
                    cardBg = Color(0x30000000),
                    textColor = tokens.sentText,
                    onClick = onOpenTransfers
                )
            }
            if (message.text.isNotBlank()) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isMe) tokens.sentText else tokens.receivedText
                )
            }
            Row(
                modifier = Modifier.align(Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = formatChatTime(message.timestamp),
                    fontSize = 10.sp,
                    color = if (isMe) tokens.timestampSent else tokens.timestampReceived
                )
                if (isMe) {
                    Icon(
                        imageVector = if (message.isRead) Icons.Rounded.DoneAll else Icons.Rounded.Done,
                        contentDescription = if (message.isRead) "Read" else "Sent",
                        tint = if (message.isRead) tokens.readCheckColor else tokens.deliveredCheckColor,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

/**
 * Discord-style full-width left-aligned flat row (NO speech bubbles).
 */
@Composable
private fun DiscordFlatRow(
    message: ChatMessage,
    tokens: ChatSkinTokens,
    linkedTransfer: TransferItem?,
    onOpenTransfers: () -> Unit
) {
    val isMe = message.isFromMe
    val avatarColor = if (isMe) Color(0xFF5865F2) else Color(0xFF23A55A)
    val senderLabel = if (isMe) "You" else "Peer"
    val senderColor = if (isMe) Color(0xFF94A3FF) else Color(0xFF57F287)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (!message.replyToText.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(start = 18.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Reply,
                    contentDescription = null,
                    tint = Color(0xFF949BA4),
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = message.replyToText,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFB5BAC1),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(avatarColor),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isMe) "Y" else "P",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = senderLabel,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = senderColor
                    )
                    Text(
                        text = formatChatTime(message.timestamp),
                        fontSize = 11.sp,
                        color = tokens.timestampReceived
                    )
                    if (isMe && message.isRead) {
                        Text(
                            text = "• Read",
                            fontSize = 10.sp,
                            color = tokens.readCheckColor
                        )
                    }
                }
                if (message.text.isNotBlank()) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.sentText
                    )
                }
                if (message.attachedFileId != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    InlineChatFileCard(
                        fileName = message.attachedFileName ?: "Attachment",
                        fileSize = message.attachedFileSize ?: 0L,
                        transfer = linkedTransfer,
                        accent = tokens.accent,
                        cardBg = Color(0xFF2B2D31),
                        textColor = tokens.sentText,
                        onClick = onOpenTransfers
                    )
                }
            }
        }
    }
}

@Composable
private fun IMessageCapsuleRow(
    message: ChatMessage,
    tokens: ChatSkinTokens,
    isLatestOutgoing: Boolean,
    linkedTransfer: TransferItem?,
    onOpenTransfers: () -> Unit
) {
    val isMe = message.isFromMe
    val bubbleBg = if (isMe) tokens.sentBubbleBg else tokens.receivedBubbleBg

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp),
        horizontalAlignment = if (isMe) Alignment.End else Alignment.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 56.dp, max = 286.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(bubbleBg)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (!message.replyToText.isNullOrBlank()) {
                QuotedReplyBox(
                    replyText = message.replyToText,
                    barColor = Color.White.copy(alpha = 0.85f),
                    bgColor = Color(0x28000000),
                    textColor = Color.White
                )
            }
            if (message.attachedFileId != null) {
                InlineChatFileCard(
                    fileName = message.attachedFileName ?: "Attachment",
                    fileSize = message.attachedFileSize ?: 0L,
                    transfer = linkedTransfer,
                    accent = Color.White,
                    cardBg = Color(0x2A000000),
                    textColor = Color.White,
                    onClick = onOpenTransfers
                )
            }
            if (message.text.isNotBlank()) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isMe) tokens.sentText else tokens.receivedText
                )
            }
        }

        if (isMe && isLatestOutgoing) {
            Text(
                text = if (message.isRead) "Read ${formatChatTime(message.timestamp)}" else "Delivered",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = tokens.timestampSent,
                modifier = Modifier
                    .padding(top = 3.dp, end = 6.dp)
                    .testTag("imessage_delivery_status")
            )
        }
    }
}

@Composable
private fun BeamDropNativeRow(
    message: ChatMessage,
    tokens: ChatSkinTokens,
    linkedTransfer: TransferItem?,
    onOpenTransfers: () -> Unit
) {
    val isMe = message.isFromMe
    val bubbleBg = if (isMe) tokens.sentBubbleBg else tokens.receivedBubbleBg
    val borderColor = if (isMe) tokens.sentBorder else tokens.receivedBorder
    val shape = if (isMe) {
        RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
    } else {
        RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 96.dp, max = 298.dp)
                .clip(shape)
                .background(bubbleBg)
                .border(1.dp, borderColor, shape)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (!message.replyToText.isNullOrBlank()) {
                QuotedReplyBox(
                    replyText = message.replyToText,
                    barColor = tokens.quoteBarColor,
                    bgColor = tokens.quoteBg,
                    textColor = tokens.sentText
                )
            }
            if (message.attachedFileId != null) {
                InlineChatFileCard(
                    fileName = message.attachedFileName ?: "Attachment",
                    fileSize = message.attachedFileSize ?: 0L,
                    transfer = linkedTransfer,
                    accent = tokens.accent,
                    cardBg = Color(0x3300E5A0),
                    textColor = tokens.sentText,
                    onClick = onOpenTransfers
                )
            }
            if (message.text.isNotBlank()) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isMe) tokens.sentText else tokens.receivedText
                )
            }
            Row(
                modifier = Modifier.align(Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = formatChatTime(message.timestamp),
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    color = if (isMe) tokens.timestampSent else tokens.timestampReceived
                )
                if (isMe) {
                    Icon(
                        imageVector = if (message.isRead) Icons.Rounded.DoneAll else Icons.Rounded.Done,
                        contentDescription = if (message.isRead) "Read" else "Delivered",
                        tint = if (message.isRead) tokens.readCheckColor else tokens.deliveredCheckColor,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun QuotedReplyBox(
    replyText: String,
    barColor: Color,
    bgColor: Color,
    textColor: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(barColor)
        )
        Text(
            text = replyText,
            style = MaterialTheme.typography.labelSmall,
            color = textColor.copy(alpha = 0.82f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
        )
    }
}

/**
 * Clickable inline file-transfer status card rendered inside the chat stream for chat-attached files.
 */
@Composable
fun InlineChatFileCard(
    fileName: String,
    fileSize: Long,
    transfer: TransferItem?,
    accent: Color,
    cardBg: Color,
    textColor: Color,
    onClick: () -> Unit
) {
    val status = transfer?.status
    val progress = transfer?.progress ?: 0f
    val statusLabel = when (status) {
        TransferStatus.IN_PROGRESS -> "${(progress * 100).toInt()}% • ${FormatUtils.formatSpeed(transfer.speedBytesPerSec)}"
        TransferStatus.QUEUED -> "Queued • AES-GCM"
        TransferStatus.COMPLETED -> if (transfer.savedPathLabel != null) "Saved • Tap to view" else "Sent • Encrypted"
        TransferStatus.FAILED -> transfer.errorMessage ?: "Transfer failed"
        TransferStatus.CANCELLED -> "Cancelled"
        null -> "Encrypted P2P file • Tap to view"
    }
    val statusIcon = when (status) {
        TransferStatus.COMPLETED -> Icons.Rounded.CheckCircle
        TransferStatus.FAILED -> Icons.Rounded.ErrorOutline
        TransferStatus.IN_PROGRESS -> if (transfer.direction == com.example.transfer.TransferDirection.SENDING) {
            Icons.Rounded.Upload
        } else {
            Icons.Rounded.Download
        }
        else -> Icons.Rounded.Description
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag("chat_inline_file_card")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(accent.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fileName,
                        style = MaterialTheme.typography.labelLarge,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${FormatUtils.formatBytes(transfer?.totalBytes ?: fileSize)} • $statusLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = textColor.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (status == TransferStatus.IN_PROGRESS || status == TransferStatus.QUEUED) {
                LinearProgressIndicator(
                    progress = { progress },
                    color = accent,
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                )
            }
        }
    }
}

@Composable
fun PeerTypingFooterIndicator(
    skin: ChatSkin,
    tokens: ChatSkinTokens
) {
    val transition = rememberInfiniteTransition(label = "typingDots")
    val dot1 by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(500), RepeatMode.Reverse),
        label = "d1"
    )
    val dot2 by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(500, delayMillis = 150), RepeatMode.Reverse),
        label = "d2"
    )
    val dot3 by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(500, delayMillis = 300), RepeatMode.Reverse),
        label = "d3"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("peer_typing_indicator"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (skin == ChatSkin.GUILD_DARK) Color(0xFF2B2D31) else tokens.receivedBubbleBg,
            border = if (skin == ChatSkin.BEAMDROP_NATIVE) {
                BorderStroke(1.dp, tokens.receivedBorder)
            } else {
                null
            }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf(dot1, dot2, dot3).forEach { alpha ->
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .alpha(alpha)
                            .clip(CircleShape)
                            .background(tokens.accent)
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Peer is typing...",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.topBarSubtitle
                )
            }
        }
    }
}

internal fun formatChatTime(timestampMs: Long): String {
    return SimpleDateFormat("h:mm a", Locale.US).format(Date(timestampMs))
}

internal fun formatChatDayHeader(timestampMs: Long): String {
    return SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(timestampMs))
}
