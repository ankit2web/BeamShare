package com.example.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.chat.ChatMsgPayload
import com.example.chat.ChatStatePayload
import com.example.crypto.E2eeCryptoManager
import com.example.webrtc.DataChannelTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Bidirectional streaming file transfer manager over WebRTC RTCDataChannel with AES-256-GCM E2EE.
 *
 * - Streams outgoing files in 32 KB chunks (strictly under the 64 KiB SCTP maxMessageSize boundary
 *   even after E2EE framing + GCM tag) without ever loading whole files into RAM.
 * - Suspends sending whenever DataChannel.bufferedAmount() > 1 MB until it drains below 512 KB,
 *   with timeout-guarded re-checks so a mid-transfer channel drop can never deadlock the worker.
 * - Processes incoming encrypted frames sequentially through a strict FIFO channel so chunks and
 *   control frames (FILE_START / FILE_END) are always decrypted and written in exact arrival order
 *   without unbounded coroutine/heap growth.
 * - Streams decrypted incoming chunks through a buffered stream directly into Downloads/P2PShare/.
 */
class FileTransferManager(
    private val context: Context,
    private val webRtcManager: DataChannelTransport,
    private val cryptoManager: E2eeCryptoManager,
    private val customDownloadDir: File? = null
) {

    companion object {
        private const val TAG = "FileTransferManager"
        private const val CHUNK_SIZE_BYTES = 32 * 1024 // 32 KiB -> <= 32,820 B encrypted (< 64 KiB SCTP safe limit)
        private const val DISK_BUFFER_BYTES = 128 * 1024
        private const val HIGH_WATER_MARK_BYTES = 1_048_576L // 1 MB backpressure limit
        private const val LOW_WATER_MARK_BYTES = 524_288L // 512 KB resume threshold
        private const val BACKPRESSURE_POLL_MS = 250L
        private const val MAX_SEND_RETRIES = 6
        private const val PROGRESS_UPDATE_INTERVAL_MS = 180L
        private const val DOWNLOAD_SUBFOLDER = "P2PShare"
    }

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Uncaught exception in FileTransferManager worker", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val sendQueue = Channel<QueuedOutgoing>(capacity = Channel.UNLIMITED)
    private val incomingQueue = Channel<IncomingPacket>(capacity = Channel.UNLIMITED)
    private val chatIncomingQueue = Channel<IncomingPacket>(capacity = Channel.UNLIMITED)
    private val incomingMutex = Mutex()
    private val sessionGeneration = AtomicLong(0L)

    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    @Volatile
    var onChatMessageReceived: ((ChatMsgPayload) -> Unit)? = null

    @Volatile
    var onChatStateReceived: ((ChatStatePayload) -> Unit)? = null

    private val activeReceivers = ConcurrentHashMap<String, ActiveIncomingFile>()

    private data class QueuedOutgoing(
        val fileId: String,
        val item: ShareableItem,
        val generation: Long
    )

    private data class IncomingPacket(
        val rawBytes: ByteArray,
        val generation: Long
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
            val packet = IncomingPacket(rawBytes, sessionGeneration.get())
            val frameType = rawBytes.firstOrNull()
            if (frameType == E2eeCryptoManager.FRAME_TYPE_CHAT_MSG ||
                frameType == E2eeCryptoManager.FRAME_TYPE_CHAT_STATE
            ) {
                // High-priority chat lane: never waits behind queued 32 KB file chunks writing to disk
                chatIncomingQueue.trySend(packet)
            } else {
                // Non-blocking FIFO enqueue preserves exact WebRTC arrival order without stalling native thread
                incomingQueue.trySend(packet)
            }
        }
        webRtcManager.onChannelClosed = {
            val closedGen = sessionGeneration.incrementAndGet()
            drainQueues()
            scope.launch {
                abortActiveTransfers("Connection closed", closedGen)
            }
        }
        startSendWorker()
        startReceiveWorker()
        startChatReceiveWorker()
    }

    /**
     * Immediately encrypts and sends a `0x04` CHAT_MSG frame over the WebRTC DataChannel without
     * waiting behind queued outgoing file transfers.
     */
    fun sendPriorityChatMessage(payload: ChatMsgPayload): Boolean {
        if (!webRtcManager.isDataChannelOpen() || !cryptoManager.isReady()) return false
        return try {
            val encrypted = cryptoManager.encryptChatMessageJson(payload.toJson())
            webRtcManager.sendBinaryFrame(encrypted)
        } catch (e: Exception) {
            Log.e(TAG, "Failed sending priority chat message", e)
            false
        }
    }

    /**
     * Immediately encrypts and sends a `0x05` CHAT_STATE frame (typing indicator / read receipt)
     * without waiting behind queued file transfers.
     */
    fun sendPriorityChatState(payload: ChatStatePayload): Boolean {
        if (!webRtcManager.isDataChannelOpen() || !cryptoManager.isReady()) return false
        return try {
            val encrypted = cryptoManager.encryptChatStateJson(payload.toJson())
            webRtcManager.sendBinaryFrame(encrypted)
        } catch (e: Exception) {
            Log.w(TAG, "Failed sending priority chat state", e)
            false
        }
    }

    fun enqueueFilesToSend(items: List<ShareableItem>): List<TransferItem> {
        if (!webRtcManager.isDataChannelOpen() || !cryptoManager.isReady()) return emptyList()
        val gen = sessionGeneration.get()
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
            sendQueue.trySend(QueuedOutgoing(fileId, item, gen))
        }
        _transfers.update { existing -> newTransfers + existing }
        return newTransfers
    }

    fun clearCompletedTransfers() {
        _transfers.update { list ->
            list.filter { it.status == TransferStatus.IN_PROGRESS || it.status == TransferStatus.QUEUED }
        }
    }

    fun reset() {
        val resetGen = sessionGeneration.incrementAndGet()
        drainQueues()
        scope.launch {
            abortActiveTransfers("Session ended", resetGen)
            _transfers.value = emptyList()
        }
    }

    private fun drainQueues() {
        while (sendQueue.tryReceive().isSuccess) {
            // discard stale outgoing jobs
        }
        while (incomingQueue.tryReceive().isSuccess) {
            // discard stale incoming frames
        }
        while (chatIncomingQueue.tryReceive().isSuccess) {
            // discard stale incoming chat packets
        }
    }

    private fun startSendWorker() {
        scope.launch {
            for (job in sendQueue) {
                try {
                    if (job.generation != sessionGeneration.get()) continue
                    streamOutgoingFile(job)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.e(TAG, "Unexpected error in send worker for ${job.fileId}", e)
                    updateTransfer(job.fileId) {
                        it.copy(
                            status = TransferStatus.FAILED,
                            errorMessage = e.message ?: "Send failed"
                        )
                    }
                }
            }
        }
    }

    private fun startReceiveWorker() {
        scope.launch {
            for (packet in incomingQueue) {
                try {
                    if (packet.generation != sessionGeneration.get()) continue
                    handleIncomingEncryptedFrame(packet.rawBytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.e(TAG, "Unexpected error in receive worker", e)
                }
            }
        }
    }

    private fun startChatReceiveWorker() {
        scope.launch {
            for (packet in chatIncomingQueue) {
                try {
                    if (packet.generation != sessionGeneration.get()) continue
                    handleIncomingChatFrame(packet.rawBytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.e(TAG, "Unexpected error in chat receive worker", e)
                }
            }
        }
    }

    private fun handleIncomingChatFrame(rawBytes: ByteArray) {
        if (!cryptoManager.isReady()) return
        val decrypted = try {
            cryptoManager.decryptFrame(rawBytes)
        } catch (e: Exception) {
            Log.e(TAG, "AES-GCM chat frame decryption failed! Dropping frame.", e)
            return
        }
        when (decrypted) {
            is E2eeCryptoManager.DecryptedFrame.ChatMessageFrame -> {
                try {
                    val payload = ChatMsgPayload.fromJson(decrypted.json)
                    onChatMessageReceived?.invoke(payload)
                } catch (e: Exception) {
                    Log.e(TAG, "Malformed 0x04 CHAT_MSG JSON", e)
                }
            }
            is E2eeCryptoManager.DecryptedFrame.ChatStateFrame -> {
                try {
                    val payload = ChatStatePayload.fromJson(decrypted.json)
                    onChatStateReceived?.invoke(payload)
                } catch (e: Exception) {
                    Log.e(TAG, "Malformed 0x05 CHAT_STATE JSON", e)
                }
            }
            else -> Unit
        }
    }

    private suspend fun streamOutgoingFile(job: QueuedOutgoing) {
        val item = job.item
        val safeName = sanitizeFileName(item.name)

        if (job.generation != sessionGeneration.get() ||
            !webRtcManager.isDataChannelOpen() ||
            !cryptoManager.isReady()
        ) {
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

                val encryptedStart = cryptoManager.encryptControlJson(startHeader)
                if (!sendFrameWithBackpressureAndRetry(encryptedStart, job.generation)) {
                    throw IllegalStateException("Failed to transmit FILE_START")
                }

                // 2. Stream file in 32 KiB chunks with AES-256-GCM encryption + backpressure
                val readBuffer = ByteArray(CHUNK_SIZE_BYTES)
                var totalSent = 0L
                var chunkIndex = 0
                var lastUiUpdate = startTimeMs

                while (true) {
                    if (job.generation != sessionGeneration.get() || !webRtcManager.isDataChannelOpen()) {
                        throw IllegalStateException("DataChannel closed mid-transfer")
                    }

                    val bytesRead = stream.read(readBuffer)
                    if (bytesRead == -1) break
                    if (bytesRead == 0) continue

                    val encryptedChunk = cryptoManager.encryptFileChunk(
                        fileId = job.fileId,
                        chunkIndex = chunkIndex,
                        plainChunk = readBuffer,
                        length = bytesRead
                    )
                    if (!sendFrameWithBackpressureAndRetry(encryptedChunk, job.generation)) {
                        throw IllegalStateException("DataChannel send rejected at chunk $chunkIndex")
                    }

                    totalSent += bytesRead
                    chunkIndex++

                    val now = System.currentTimeMillis()
                    val reachedKnownTotal = item.sizeBytes > 0L && totalSent >= item.sizeBytes
                    if (now - lastUiUpdate >= PROGRESS_UPDATE_INTERVAL_MS || reachedKnownTotal) {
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
                val endFooter = JSONObject().apply {
                    put("action", "FILE_END")
                    put("fileId", job.fileId)
                    put("totalChunks", chunkIndex)
                }.toString()
                val encryptedEnd = cryptoManager.encryptControlJson(endFooter)
                if (!sendFrameWithBackpressureAndRetry(encryptedEnd, job.generation)) {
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
        } catch (e: CancellationException) {
            throw e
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
     * Waits for WebRTC buffer drain and retries transient `dc.send() == false` spikes while the
     * DataChannel remains open, avoiding spurious mid-transfer aborts under heavy throughput.
     */
    private suspend fun sendFrameWithBackpressureAndRetry(
        frame: ByteArray,
        expectedGeneration: Long
    ): Boolean {
        for (attempt in 0..MAX_SEND_RETRIES) {
            awaitBackpressureIfNeeded(expectedGeneration)
            if (expectedGeneration != sessionGeneration.get() || !webRtcManager.isDataChannelOpen()) {
                return false
            }
            if (webRtcManager.sendBinaryFrame(frame)) {
                return true
            }
            if (attempt < MAX_SEND_RETRIES) {
                // Transient SCTP buffer pressure; pause briefly and let buffer drain before retry
                delay((attempt + 1) * 40L)
            }
        }
        return false
    }

    /**
     * Suspends the coroutine when WebRTC DataChannel bufferedAmount exceeds 1 MB until it drains
     * below 512 KB, the channel closes, or the session resets. Uses a bounded poll timeout so a
     * missed onBufferedAmountChange callback on abrupt disconnect can never deadlock the worker.
     */
    private suspend fun awaitBackpressureIfNeeded(expectedGeneration: Long) {
        while (expectedGeneration == sessionGeneration.get() &&
            webRtcManager.isDataChannelOpen() &&
            webRtcManager.currentBufferedAmount() > HIGH_WATER_MARK_BYTES
        ) {
            withTimeoutOrNull(BACKPRESSURE_POLL_MS) {
                webRtcManager.bufferedAmountFlow.first { amount ->
                    amount <= LOW_WATER_MARK_BYTES ||
                        !webRtcManager.isDataChannelOpen() ||
                        expectedGeneration != sessionGeneration.get()
                }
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
                is E2eeCryptoManager.DecryptedFrame.ChatMessageFrame -> {
                    runCatching { ChatMsgPayload.fromJson(decrypted.json) }
                        .onSuccess { onChatMessageReceived?.invoke(it) }
                }
                is E2eeCryptoManager.DecryptedFrame.ChatStateFrame -> {
                    runCatching { ChatStatePayload.fromJson(decrypted.json) }
                        .onSuccess { onChatStateReceived?.invoke(it) }
                }
            }
        }
    }

    private fun handleControlMessage(jsonStr: String) {
        try {
            val json = JSONObject(jsonStr)
            when (val action = json.optString("action")) {
                "FILE_START" -> {
                    val fileId = json.getString("fileId")
                    if (fileId.isBlank()) return
                    // Ignore duplicate FILE_START packets so we never leak sinks or duplicate Compose keys
                    if (activeReceivers.containsKey(fileId) ||
                        _transfers.value.any { it.fileId == fileId }
                    ) {
                        Log.w(TAG, "Ignoring duplicate FILE_START for fileId=$fileId")
                        return
                    }

                    val rawFileName = json.optString("fileName", "received_file")
                    val safeName = sanitizeFileName(rawFileName)
                    val mimeType = json.optString("mimeType", "application/octet-stream")
                        .ifBlank { "application/octet-stream" }
                    val fileSize = json.optLong("fileSize", 0L).coerceAtLeast(0L)

                    val sink = try {
                        createDownloadSink(safeName, mimeType)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed creating download sink for $safeName", e)
                        val failedItem = TransferItem(
                            fileId = fileId,
                            fileName = safeName,
                            mimeType = mimeType,
                            totalBytes = fileSize,
                            transferredBytes = 0L,
                            direction = TransferDirection.RECEIVING,
                            status = TransferStatus.FAILED,
                            errorMessage = e.message ?: "Unable to create download file",
                            encrypted = true
                        )
                        _transfers.update { existing ->
                            if (existing.any { it.fileId == fileId }) existing else listOf(failedItem) + existing
                        }
                        return
                    }

                    val now = System.currentTimeMillis()
                    val receiver = ActiveIncomingFile(
                        fileId = fileId,
                        fileName = safeName,
                        mimeType = mimeType,
                        totalBytes = fileSize,
                        outputStream = BufferedOutputStream(sink.outputStream, DISK_BUFFER_BYTES),
                        mediaStoreUri = sink.mediaStoreUri,
                        legacyFile = sink.legacyFile,
                        startedAtMs = now,
                        lastUiUpdateMs = now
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
                    _transfers.update { existing ->
                        if (existing.any { it.fileId == fileId }) existing else listOf(item) + existing
                    }
                }

                "FILE_END" -> {
                    val fileId = json.getString("fileId")
                    val expectedTotalChunks = json.optInt("totalChunks", -1)
                    val receiver = activeReceivers.remove(fileId) ?: return
                    try {
                        if (expectedTotalChunks >= 0 && receiver.expectedChunkIndex != expectedTotalChunks) {
                            throw IllegalStateException(
                                "Incomplete file: received ${receiver.expectedChunkIndex}/$expectedTotalChunks chunks"
                            )
                        }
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
                            it.copy(
                                status = TransferStatus.FAILED,
                                errorMessage = e.message ?: "Failed saving file"
                            )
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
            val reachedKnownTotal = receiver.totalBytes > 0L && receiver.receivedBytes >= receiver.totalBytes
            if (now - receiver.lastUiUpdateMs >= PROGRESS_UPDATE_INTERVAL_MS || reachedKnownTotal) {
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

    private suspend fun abortActiveTransfers(reason: String, targetGeneration: Long) {
        incomingMutex.withLock {
            if (targetGeneration != sessionGeneration.get()) return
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
        if (customDownloadDir != null) {
            if (!customDownloadDir.exists()) customDownloadDir.mkdirs()
            val outFile = uniqueLegacyFile(customDownloadDir, safeName)
            val canonicalTarget = customDownloadDir.canonicalPath
            val canonicalFile = outFile.canonicalPath
            require(canonicalFile.startsWith(canonicalTarget + File.separator)) {
                "Path traversal detected"
            }
            return DownloadSink(outputStream = FileOutputStream(outFile), mediaStoreUri = null, legacyFile = outFile)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val contentValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                if (mimeType.isNotBlank() && !mimeType.contains("*")) {
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                }
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOAD_SUBFOLDER")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = try {
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
            } catch (e: IllegalArgumentException) {
                // Some Android OEMs reject mismatched MIME_TYPE vs DISPLAY_NAME; retry without MIME_TYPE
                Log.w(TAG, "MediaStore rejected MIME_TYPE=$mimeType for $safeName; retrying without MIME", e)
                val fallbackValues = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOAD_SUBFOLDER")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, fallbackValues)
            } ?: throw IllegalStateException("MediaStore refused to create download entry")

            val os = try {
                resolver.openOutputStream(uri)
            } catch (e: Exception) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
                throw e
            } ?: run {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
                throw IllegalStateException("Failed to open MediaStore OutputStream")
            }
            DownloadSink(outputStream = os, mediaStoreUri = uri, legacyFile = null)
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = File(downloadsDir, DOWNLOAD_SUBFOLDER).apply {
                if (!exists()) mkdirs()
            }
            val outFile = uniqueLegacyFile(targetDir, safeName)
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
