package com.example.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.crypto.E2eeCryptoManager
import com.example.webrtc.WebRtcManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Bidirectional streaming file transfer manager over WebRTC RTCDataChannel with AES-256-GCM E2EE.
 *
 * - Streams outgoing files in 64 KB chunks without ever loading whole files into RAM.
 * - Suspends sending whenever DataChannel.bufferedAmount() > 1 MB until onBufferedAmountChange drops below 512 KB.
 * - Streams decrypted incoming chunks directly into Downloads/P2PShare/ using MediaStore.
 */
class FileTransferManager(
    private val context: Context,
    private val webRtcManager: WebRtcManager,
    private val cryptoManager: E2eeCryptoManager
) {

    companion object {
        private const val TAG = "FileTransferManager"
        private const val CHUNK_SIZE_BYTES = 64 * 1024 // 64 KB chunks
        private const val HIGH_WATER_MARK_BYTES = 1_048_576L // 1 MB backpressure limit
        private const val LOW_WATER_MARK_BYTES = 524_288L // 512 KB resume threshold
        private const val PROGRESS_UPDATE_INTERVAL_MS = 180L
        private const val DOWNLOAD_SUBFOLDER = "P2PShare"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendQueue = Channel<QueuedOutgoing>(capacity = Channel.UNLIMITED)
    private val incomingMutex = Mutex()

    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val activeReceivers = ConcurrentHashMap<String, ActiveIncomingFile>()

    private data class QueuedOutgoing(
        val fileId: String,
        val item: ShareableItem
    )

    private class ActiveIncomingFile(
        val fileId: String,
        val fileName: String,
        val mimeType: String,
        val totalBytes: Long,
        val outputStream: OutputStream,
        val mediaStoreUri: Uri?,
        val legacyFile: File?,
        val startedAtMs: Long = System.currentTimeMillis(),
        var receivedBytes: Long = 0L,
        var expectedChunkIndex: Int = 0,
        var lastUiUpdateMs: Long = 0L
    )

    init {
        webRtcManager.onBinaryFrameReceived = { rawBytes ->
            scope.launch {
                handleIncomingEncryptedFrame(rawBytes)
            }
        }
        webRtcManager.onChannelClosed = {
            scope.launch {
                abortActiveTransfers("Connection closed")
            }
        }
        startSendWorker()
    }

    fun enqueueFilesToSend(items: List<ShareableItem>) {
        if (!webRtcManager.isDataChannelOpen() || !cryptoManager.isReady()) return
        val newTransfers = mutableListOf<TransferItem>()
        for (item in items) {
            val fileId = UUID.randomUUID().toString().replace("-", "").take(16)
            newTransfers.add(
                TransferItem(
                    fileId = fileId,
                    fileName = sanitizeFileName(item.name),
                    mimeType = item.mimeType,
                    totalBytes = item.sizeBytes,
                    transferredBytes = 0L,
                    direction = TransferDirection.SENDING,
                    status = TransferStatus.QUEUED,
                    encrypted = true
                )
            )
            sendQueue.trySend(QueuedOutgoing(fileId, item))
        }
        _transfers.update { existing -> newTransfers + existing }
    }

    fun clearCompletedTransfers() {
        _transfers.update { list ->
            list.filter { it.status == TransferStatus.IN_PROGRESS || it.status == TransferStatus.QUEUED }
        }
    }

    fun reset() {
        scope.launch {
            abortActiveTransfers("Session ended")
            _transfers.value = emptyList()
        }
    }

    private fun startSendWorker() {
        scope.launch {
            for (job in sendQueue) {
                streamOutgoingFile(job)
            }
        }
    }

    private suspend fun streamOutgoingFile(job: QueuedOutgoing) {
        val item = job.item
        val safeName = sanitizeFileName(item.name)

        if (!webRtcManager.isDataChannelOpen() || !cryptoManager.isReady()) {
            updateTransfer(job.fileId) {
                it.copy(status = TransferStatus.FAILED, errorMessage = "Tunnel not open")
            }
            return
        }

        val inputStream = openItemInputStream(item)
        if (inputStream == null) {
            updateTransfer(job.fileId) {
                it.copy(status = TransferStatus.FAILED, errorMessage = "Unable to open source file")
            }
            return
        }

        val startTimeMs = System.currentTimeMillis()
        updateTransfer(job.fileId) { it.copy(status = TransferStatus.IN_PROGRESS) }

        try {
            inputStream.use { stream ->
                // 1. Send encrypted FILE_START JSON header
                val startHeader = JSONObject().apply {
                    put("action", "FILE_START")
                    put("fileId", job.fileId)
                    put("fileName", safeName)
                    put("mimeType", item.mimeType)
                    put("fileSize", item.sizeBytes)
                }.toString()

                awaitBackpressureIfNeeded()
                val encryptedStart = cryptoManager.encryptControlJson(startHeader)
                if (!webRtcManager.sendBinaryFrame(encryptedStart)) {
                    throw IllegalStateException("Failed to transmit FILE_START")
                }

                // 2. Stream file in 64 KB chunks with AES-256-GCM encryption + backpressure
                val readBuffer = ByteArray(CHUNK_SIZE_BYTES)
                var totalSent = 0L
                var chunkIndex = 0
                var lastUiUpdate = 0L

                while (true) {
                    val bytesRead = stream.read(readBuffer)
                    if (bytesRead == -1) break

                    awaitBackpressureIfNeeded()
                    if (!webRtcManager.isDataChannelOpen()) {
                        throw IllegalStateException("DataChannel closed mid-transfer")
                    }

                    val encryptedChunk = cryptoManager.encryptFileChunk(
                        fileId = job.fileId,
                        chunkIndex = chunkIndex,
                        plainChunk = readBuffer,
                        length = bytesRead
                    )
                    if (!webRtcManager.sendBinaryFrame(encryptedChunk)) {
                        throw IllegalStateException("DataChannel send rejected at chunk $chunkIndex")
                    }

                    totalSent += bytesRead
                    chunkIndex++

                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdate >= PROGRESS_UPDATE_INTERVAL_MS || totalSent >= item.sizeBytes) {
                        lastUiUpdate = now
                        val elapsedSec = ((now - startTimeMs).coerceAtLeast(1L)) / 1000.0
                        val speed = (totalSent / elapsedSec).toLong()
                        updateTransfer(job.fileId) {
                            it.copy(
                                transferredBytes = totalSent,
                                totalBytes = maxOf(it.totalBytes, totalSent),
                                speedBytesPerSec = speed
                            )
                        }
                    }
                }

                // 3. Send encrypted FILE_END JSON footer
                awaitBackpressureIfNeeded()
                val endFooter = JSONObject().apply {
                    put("action", "FILE_END")
                    put("fileId", job.fileId)
                    put("totalChunks", chunkIndex)
                }.toString()
                val encryptedEnd = cryptoManager.encryptControlJson(endFooter)
                if (!webRtcManager.sendBinaryFrame(encryptedEnd)) {
                    throw IllegalStateException("Failed to transmit FILE_END")
                }

                val elapsedSec = ((System.currentTimeMillis() - startTimeMs).coerceAtLeast(1L)) / 1000.0
                updateTransfer(job.fileId) {
                    it.copy(
                        transferredBytes = totalSent,
                        totalBytes = maxOf(it.totalBytes, totalSent),
                        status = TransferStatus.COMPLETED,
                        speedBytesPerSec = (totalSent / elapsedSec).toLong()
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error sending ${item.name}", e)
            updateTransfer(job.fileId) {
                it.copy(
                    status = TransferStatus.FAILED,
                    errorMessage = e.message ?: "Send failed"
                )
            }
        }
    }

    /**
     * Suspends the coroutine when WebRTC DataChannel bufferedAmount exceeds 1 MB until
     * onBufferedAmountChange drops back below 512 KB (or channel closes).
     */
    private suspend fun awaitBackpressureIfNeeded() {
        if (webRtcManager.currentBufferedAmount() > HIGH_WATER_MARK_BYTES) {
            webRtcManager.bufferedAmountFlow.first { amount ->
                amount <= LOW_WATER_MARK_BYTES || !webRtcManager.isDataChannelOpen()
            }
        }
    }

    private suspend fun handleIncomingEncryptedFrame(rawBytes: ByteArray) {
        if (!cryptoManager.isReady()) return
        val decrypted = try {
            cryptoManager.decryptFrame(rawBytes)
        } catch (e: Exception) {
            Log.e(TAG, "AES-GCM decryption/authentication failed! Dropping tampered/corrupt frame.", e)
            return
        }

        incomingMutex.withLock {
            when (decrypted) {
                is E2eeCryptoManager.DecryptedFrame.Control -> handleControlMessage(decrypted.json)
                is E2eeCryptoManager.DecryptedFrame.FileChunk -> handleFileChunk(
                    fileId = decrypted.fileId,
                    chunkIndex = decrypted.chunkIndex,
                    data = decrypted.data
                )
            }
        }
    }

    private fun handleControlMessage(jsonStr: String) {
        try {
            val json = JSONObject(jsonStr)
            when (val action = json.optString("action")) {
                "FILE_START" -> {
                    val fileId = json.getString("fileId")
                    val rawFileName = json.optString("fileName", "received_file")
                    val safeName = sanitizeFileName(rawFileName)
                    val mimeType = json.optString("mimeType", "application/octet-stream")
                        .ifBlank { "application/octet-stream" }
                    val fileSize = json.optLong("fileSize", 0L).coerceAtLeast(0L)

                    val sink = createDownloadSink(safeName, mimeType)
                    val receiver = ActiveIncomingFile(
                        fileId = fileId,
                        fileName = safeName,
                        mimeType = mimeType,
                        totalBytes = fileSize,
                        outputStream = sink.outputStream,
                        mediaStoreUri = sink.mediaStoreUri,
                        legacyFile = sink.legacyFile
                    )
                    activeReceivers[fileId] = receiver

                    val item = TransferItem(
                        fileId = fileId,
                        fileName = safeName,
                        mimeType = mimeType,
                        totalBytes = fileSize,
                        transferredBytes = 0L,
                        direction = TransferDirection.RECEIVING,
                        status = TransferStatus.IN_PROGRESS,
                        savedUri = sink.mediaStoreUri,
                        savedPathLabel = "Downloads/$DOWNLOAD_SUBFOLDER/$safeName",
                        encrypted = true
                    )
                    _transfers.update { listOf(item) + it }
                }

                "FILE_END" -> {
                    val fileId = json.getString("fileId")
                    val receiver = activeReceivers.remove(fileId) ?: return
                    try {
                        receiver.outputStream.flush()
                        receiver.outputStream.close()
                        finalizeDownloadSink(receiver.mediaStoreUri)
                        val elapsedSec = ((System.currentTimeMillis() - receiver.startedAtMs).coerceAtLeast(1L)) / 1000.0
                        updateTransfer(fileId) {
                            it.copy(
                                transferredBytes = receiver.receivedBytes,
                                totalBytes = maxOf(it.totalBytes, receiver.receivedBytes),
                                status = TransferStatus.COMPLETED,
                                speedBytesPerSec = (receiver.receivedBytes / elapsedSec).toLong(),
                                savedUri = receiver.mediaStoreUri ?: receiver.legacyFile?.let(Uri::fromFile)
                            )
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error finalizing received file $fileId", e)
                        cleanupFailedSink(receiver)
                        updateTransfer(fileId) {
                            it.copy(status = TransferStatus.FAILED, errorMessage = "Failed saving file")
                        }
                    }
                }

                else -> Log.d(TAG, "Ignored unknown control action: $action")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Malformed control JSON", e)
        }
    }

    private fun handleFileChunk(fileId: String, chunkIndex: Int, data: ByteArray) {
        val receiver = activeReceivers[fileId] ?: return
        try {
            if (chunkIndex != receiver.expectedChunkIndex) {
                throw IllegalStateException("Unexpected chunk index $chunkIndex (expected ${receiver.expectedChunkIndex})")
            }
            receiver.outputStream.write(data)
            receiver.receivedBytes += data.size
            receiver.expectedChunkIndex++

            val now = System.currentTimeMillis()
            if (now - receiver.lastUiUpdateMs >= PROGRESS_UPDATE_INTERVAL_MS || receiver.receivedBytes >= receiver.totalBytes) {
                receiver.lastUiUpdateMs = now
                val elapsedSec = ((now - receiver.startedAtMs).coerceAtLeast(1L)) / 1000.0
                val speed = (receiver.receivedBytes / elapsedSec).toLong()
                updateTransfer(fileId) {
                    it.copy(
                        transferredBytes = receiver.receivedBytes,
                        totalBytes = maxOf(it.totalBytes, receiver.receivedBytes),
                        speedBytesPerSec = speed
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Chunk write failed for $fileId", e)
            activeReceivers.remove(fileId)
            cleanupFailedSink(receiver)
            updateTransfer(fileId) {
                it.copy(status = TransferStatus.FAILED, errorMessage = e.message ?: "Write error")
            }
        }
    }

    private suspend fun abortActiveTransfers(reason: String) {
        incomingMutex.withLock {
            activeReceivers.values.forEach { receiver ->
                cleanupFailedSink(receiver)
            }
            activeReceivers.clear()
        }
        _transfers.update { list ->
            list.map { item ->
                if (item.status == TransferStatus.IN_PROGRESS || item.status == TransferStatus.QUEUED) {
                    item.copy(status = TransferStatus.FAILED, errorMessage = reason)
                } else {
                    item
                }
            }
        }
    }

    private fun openItemInputStream(item: ShareableItem): InputStream? {
        return try {
            if (!item.apkFilePath.isNullOrBlank()) {
                val apkFile = File(item.apkFilePath)
                if (apkFile.exists() && apkFile.canRead()) {
                    return FileInputStream(apkFile)
                }
            }
            context.contentResolver.openInputStream(item.uri)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open stream for ${item.name}", e)
            null
        }
    }

    private data class DownloadSink(
        val outputStream: OutputStream,
        val mediaStoreUri: Uri?,
        val legacyFile: File?
    )

    private fun createDownloadSink(safeName: String, mimeType: String): DownloadSink {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val contentValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOAD_SUBFOLDER")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                ?: throw IllegalStateException("MediaStore refused to create download entry")
            val os = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("Failed to open MediaStore OutputStream")
            DownloadSink(outputStream = os, mediaStoreUri = uri, legacyFile = null)
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = File(downloadsDir, DOWNLOAD_SUBFOLDER).apply {
                if (!exists()) mkdirs()
            }
            val outFile = uniqueLegacyFile(targetDir, safeName)
            // Verify strict confinement inside targetDir
            val canonicalTarget = targetDir.canonicalPath
            val canonicalFile = outFile.canonicalPath
            require(canonicalFile.startsWith(canonicalTarget + File.separator)) {
                "Path traversal detected"
            }
            DownloadSink(outputStream = FileOutputStream(outFile), mediaStoreUri = null, legacyFile = outFile)
        }
    }

    private fun finalizeDownloadSink(mediaStoreUri: Uri?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaStoreUri != null) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            context.contentResolver.update(mediaStoreUri, values, null, null)
        }
    }

    private fun cleanupFailedSink(receiver: ActiveIncomingFile) {
        try {
            receiver.outputStream.close()
        } catch (_: Exception) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && receiver.mediaStoreUri != null) {
                context.contentResolver.delete(receiver.mediaStoreUri, null, null)
            } else {
                receiver.legacyFile?.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun uniqueLegacyFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dotIndex = name.lastIndexOf('.')
        val base = if (dotIndex > 0) name.substring(0, dotIndex) else name
        val ext = if (dotIndex > 0) name.substring(dotIndex) else ""
        var counter = 1
        while (candidate.exists() && counter < 10_000) {
            candidate = File(dir, "${base}_$counter$ext")
            counter++
        }
        return candidate
    }

    private fun updateTransfer(fileId: String, transform: (TransferItem) -> TransferItem) {
        _transfers.update { list ->
            list.map { item -> if (item.fileId == fileId) transform(item) else item }
        }
    }

    /**
     * Strictly sanitizes peer-supplied filenames to prevent directory traversal or invalid FS chars.
     */
    internal fun sanitizeFileName(raw: String): String {
        val baseOnly = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = baseOnly
            .replace("..", "_")
            .replace(Regex("[\\x00-\\x1F\\x7F<>:\"|?*]"), "_")
            .trim()
            .trimStart('.')
        return if (cleaned.isBlank()) {
            "beamdrop_${System.currentTimeMillis()}"
        } else {
            cleaned.take(128)
        }
    }
}
