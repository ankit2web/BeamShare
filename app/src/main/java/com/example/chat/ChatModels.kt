package com.example.chat

import org.json.JSONObject

enum class ChatSkin(
    val displayName: String,
    val styleSubtitle: String
) {
    CLASSIC_GREEN("Classic Green", "WhatsApp Style"),
    OCEAN_BLUE("Ocean Blue", "Telegram Style"),
    GUILD_DARK("Guild Dark", "Discord Style"),
    CLEAN_PILL("Clean Pill", "iMessage Style"),
    BEAMDROP_NATIVE("BeamDrop Native", "BeamDrop Style");

    companion object {
        fun fromStorageKey(key: String?): ChatSkin {
            if (key.isNullOrBlank()) return BEAMDROP_NATIVE
            return entries.firstOrNull { it.name == key } ?: BEAMDROP_NATIVE
        }
    }
}

data class ChatMessage(
    val id: String,
    val text: String,
    val timestamp: Long,
    val isFromMe: Boolean,
    val replyToText: String? = null,
    val isRead: Boolean = false,
    val isDelivered: Boolean = true,
    val attachedFileId: String? = null,
    val attachedFileName: String? = null,
    val attachedFileSize: Long? = null
)

/**
 * Wire payload for DataChannel binary frame type `0x04` (CHAT_MSG).
 * Encrypted with AES-256-GCM using the session key and frame type AAD.
 */
data class ChatMsgPayload(
    val id: String,
    val text: String,
    val timestamp: Long,
    val replyToText: String? = null,
    val fileId: String? = null,
    val fileName: String? = null,
    val fileSize: Long? = null
) {
    fun toJson(): String = JSONObject().apply {
        put("id", id)
        put("text", text)
        put("timestamp", timestamp)
        if (!replyToText.isNullOrBlank()) put("replyToText", replyToText)
        if (!fileId.isNullOrBlank()) put("fileId", fileId)
        if (!fileName.isNullOrBlank()) put("fileName", fileName)
        if (fileSize != null && fileSize >= 0L) put("fileSize", fileSize)
    }.toString()

    companion object {
        fun fromJson(jsonStr: String): ChatMsgPayload {
            val obj = JSONObject(jsonStr)
            return ChatMsgPayload(
                id = obj.getString("id"),
                text = obj.optString("text", ""),
                timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                replyToText = obj.optString("replyToText", "").ifBlank { null },
                fileId = obj.optString("fileId", "").ifBlank { null },
                fileName = obj.optString("fileName", "").ifBlank { null },
                fileSize = if (obj.has("fileSize")) obj.optLong("fileSize", -1L).takeIf { it >= 0L } else null
            )
        }
    }
}

/**
 * Wire payload for DataChannel binary frame type `0x05` (CHAT_STATE).
 * Carries typing indicator updates and message read receipts.
 */
data class ChatStatePayload(
    val isTyping: Boolean,
    val readMessageId: String? = null
) {
    fun toJson(): String = JSONObject().apply {
        put("isTyping", isTyping)
        if (!readMessageId.isNullOrBlank()) put("readMessageId", readMessageId)
    }.toString()

    companion object {
        fun fromJson(jsonStr: String): ChatStatePayload {
            val obj = JSONObject(jsonStr)
            return ChatStatePayload(
                isTyping = obj.optBoolean("isTyping", false),
                readMessageId = obj.optString("readMessageId", "").ifBlank { null }
            )
        }
    }
}
