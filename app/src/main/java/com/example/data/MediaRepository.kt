package com.example.data

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.example.transfer.MediaCategory
import com.example.transfer.ShareableItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Queries device storage and installed applications for the 5 dedicated media tabs:
 * Images, Videos, APKs (installed apps + .apk files), Docs (MediaStore + SAF picker), and Audio.
 */
class MediaRepository(private val context: Context) {

    suspend fun loadImages(): List<ShareableItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ShareableItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_MODIFIED
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    result.add(
                        ShareableItem(
                            id = "img_$id",
                            name = cursor.getString(nameCol) ?: "IMG_$id.jpg",
                            uri = uri,
                            sizeBytes = size,
                            mimeType = cursor.getString(mimeCol) ?: "image/jpeg",
                            category = MediaCategory.IMAGES,
                            dateModifiedSec = cursor.getLong(dateCol)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            // Permission not granted yet
        }
        result
    }

    suspend fun loadVideos(): List<ShareableItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ShareableItem>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_MODIFIED
        )
        val sortOrder = "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    result.add(
                        ShareableItem(
                            id = "vid_$id",
                            name = cursor.getString(nameCol) ?: "VID_$id.mp4",
                            uri = uri,
                            sizeBytes = size,
                            mimeType = cursor.getString(mimeCol) ?: "video/mp4",
                            category = MediaCategory.VIDEOS,
                            durationMs = cursor.getLong(durCol),
                            dateModifiedSec = cursor.getLong(dateCol)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
        }
        result
    }

    suspend fun loadApksAndInstalledApps(): List<ShareableItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ShareableItem>()
        val pm = context.packageManager

        // 1. Installed launchable applications via PackageManager (<queries> MAIN/LAUNCHER)
        try {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }

            val seenPackages = HashSet<String>()
            for (info in resolved) {
                val appInfo = info.activityInfo?.applicationInfo ?: continue
                val pkg = appInfo.packageName ?: continue
                if (!seenPackages.add(pkg)) continue

                val sourceDir = appInfo.publicSourceDir ?: appInfo.sourceDir ?: continue
                val apkFile = File(sourceDir)
                if (!apkFile.exists() || !apkFile.canRead()) continue

                val label = pm.getApplicationLabel(appInfo)?.toString()?.trim().orEmpty()
                    .ifBlank { pkg }
                val safeApkName = "${label.replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk"
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

                result.add(
                    ShareableItem(
                        id = "app_$pkg",
                        name = safeApkName,
                        uri = Uri.fromFile(apkFile),
                        sizeBytes = apkFile.length(),
                        mimeType = "application/vnd.android.package-archive",
                        category = MediaCategory.APKS,
                        packageName = pkg,
                        apkFilePath = sourceDir,
                        subtitle = if (isSystem) "$label • System App" else "$label • Installed App"
                    )
                )
            }
        } catch (_: Exception) {
        }

        // 2. Standalone .apk files discovered via MediaStore.Files
        try {
            val filesUri = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_MODIFIED
            )
            val selection = "${MediaStore.Files.FileColumns.MIME_TYPE} = ? OR ${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
            val selectionArgs = arrayOf("application/vnd.android.package-archive", "%.apk")

            context.contentResolver.query(
                filesUri,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val name = cursor.getString(nameCol) ?: "package_$id.apk"
                    val uri = ContentUris.withAppendedId(filesUri, id)
                    result.add(
                        ShareableItem(
                            id = "apk_file_$id",
                            name = name,
                            uri = uri,
                            sizeBytes = size,
                            mimeType = "application/vnd.android.package-archive",
                            category = MediaCategory.APKS,
                            subtitle = "APK file in storage",
                            dateModifiedSec = cursor.getLong(dateCol)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        result.sortedWith(compareBy<ShareableItem> { it.packageName == null }.thenBy { it.subtitle ?: it.name })
    }

    suspend fun loadDocuments(): List<ShareableItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ShareableItem>()
        val docExtensions = listOf("%.pdf", "%.doc", "%.docx", "%.txt", "%.zip", "%.rar", "%.7z", "%.csv", "%.xlsx", "%.pptx")
        val selection = docExtensions.joinToString(" OR ") {
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        }
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.DATE_MODIFIED
        )
        try {
            val filesUri = MediaStore.Files.getContentUri("external")
            context.contentResolver.query(
                filesUri,
                projection,
                selection,
                docExtensions.toTypedArray(),
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val name = cursor.getString(nameCol) ?: "document_$id"
                    val mime = cursor.getString(mimeCol) ?: guessMimeType(name)
                    val uri = ContentUris.withAppendedId(filesUri, id)
                    result.add(
                        ShareableItem(
                            id = "doc_$id",
                            name = name,
                            uri = uri,
                            sizeBytes = size,
                            mimeType = mime,
                            category = MediaCategory.DOCS,
                            subtitle = name.substringAfterLast('.', "FILE").uppercase(),
                            dateModifiedSec = cursor.getLong(dateCol)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        result
    }

    suspend fun loadAudio(): List<ShareableItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ShareableItem>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_MODIFIED
        )
        val sortOrder = "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                    result.add(
                        ShareableItem(
                            id = "aud_$id",
                            name = cursor.getString(nameCol) ?: "AUDIO_$id.mp3",
                            uri = uri,
                            sizeBytes = size,
                            mimeType = cursor.getString(mimeCol) ?: "audio/mpeg",
                            category = MediaCategory.AUDIO,
                            durationMs = cursor.getLong(durCol),
                            subtitle = artist ?: "Audio track",
                            dateModifiedSec = cursor.getLong(dateCol)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
        }
        result
    }

    /**
     * Resolves metadata for user-selected URIs from SAF (OpenMultipleDocuments) or the Android
     * Photo Picker (PickMultipleVisualMedia) without requiring broad storage permissions.
     */
    suspend fun resolvePickedUris(uris: List<Uri>, fallbackCategory: MediaCategory): List<ShareableItem> =
        withContext(Dispatchers.IO) {
            uris.mapNotNull { uri ->
                try {
                    var displayName = "picked_file"
                    var size = 0L
                    context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (nameIdx >= 0) {
                                displayName = cursor.getString(nameIdx) ?: displayName
                            }
                            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                size = cursor.getLong(sizeIdx)
                            }
                        }
                    }
                    if (size <= 0L) {
                        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                            if (afd.length > 0) size = afd.length
                        }
                    }
                    val mime = context.contentResolver.getType(uri) ?: guessMimeType(displayName)
                    val resolvedCategory = when {
                        mime.startsWith("image/") -> MediaCategory.IMAGES
                        mime.startsWith("video/") -> MediaCategory.VIDEOS
                        mime.startsWith("audio/") -> MediaCategory.AUDIO
                        displayName.endsWith(".apk", ignoreCase = true) -> MediaCategory.APKS
                        else -> fallbackCategory
                    }
                    ShareableItem(
                        id = "saf_${uri.toString().hashCode()}_${displayName.hashCode()}",
                        name = displayName,
                        uri = uri,
                        sizeBytes = size,
                        mimeType = mime,
                        category = resolvedCategory,
                        subtitle = displayName.substringAfterLast('.', "FILE").uppercase()
                    )
                } catch (_: Exception) {
                    null
                }
            }
        }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
