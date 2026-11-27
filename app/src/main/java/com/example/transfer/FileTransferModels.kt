package com.example.transfer

import android.net.Uri
import java.util.Locale

enum class MediaCategory(val title: String) {
    IMAGES("Images"),
    VIDEOS("Videos"),
    APKS("APKs"),
    DOCS("Docs"),
    AUDIO("Audio")
}

data class ShareableItem(
    val id: String,
    val name: String,
    val uri: Uri,
    val sizeBytes: Long,
    val mimeType: String,
    val category: MediaCategory,
    val durationMs: Long? = null,
    val packageName: String? = null,
    val apkFilePath: String? = null,
    val subtitle: String? = null,
    val dateModifiedSec: Long = 0L
)

enum class TransferDirection {
    SENDING,
    RECEIVING
}

enum class TransferStatus {
    QUEUED,
    IN_PROGRESS,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class TransferItem(
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val transferredBytes: Long = 0L,
    val direction: TransferDirection,
    val status: TransferStatus = TransferStatus.QUEUED,
    val speedBytesPerSec: Long = 0L,
    val savedUri: Uri? = null,
    val savedPathLabel: String? = null,
    val errorMessage: String? = null,
    val encrypted: Boolean = true
) {
    val progress: Float
        get() = if (totalBytes <= 0L) {
            if (status == TransferStatus.COMPLETED) 1f else 0f
        } else {
            (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        }
}

object FormatUtils {
    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatDuration(durationMs: Long?): String {
        if (durationMs == null || durationMs <= 0L) return "0:00"
        val totalSeconds = durationMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }
}
