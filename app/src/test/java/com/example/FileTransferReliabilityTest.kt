package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.crypto.E2eeCryptoManager
import com.example.transfer.FileTransferManager
import com.example.transfer.MediaCategory
import com.example.transfer.ShareableItem
import com.example.transfer.TransferDirection
import com.example.transfer.TransferStatus
import com.example.webrtc.DataChannelTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FileTransferReliabilityTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var sourceDir: File
    private lateinit var peerADownloadDir: File
    private lateinit var peerBDownloadDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "beamdrop_test_${System.nanoTime()}").apply { mkdirs() }
        sourceDir = File(tempRoot, "src").apply { mkdirs() }
        peerADownloadDir = File(tempRoot, "dl_a").apply { mkdirs() }
        peerBDownloadDir = File(tempRoot, "dl_b").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    private class FakeDataChannelTransport : DataChannelTransport {
        private val _bufferedAmount = MutableStateFlow(0L)
        override val bufferedAmountFlow: StateFlow<Long> = _bufferedAmount.asStateFlow()
        override var onBinaryFrameReceived: ((ByteArray) -> Unit)? = null
        override var onChannelClosed: (() -> Unit)? = null

        var peer: FakeDataChannelTransport? = null
        val isOpen = AtomicBoolean(true)
        val bufferedBytes = AtomicLong(0L)
        val sentFrames = CopyOnWriteArrayList<ByteArray>()
        val transientFailuresRemaining = AtomicInteger(0)
        var dropChunkPredicate: ((ByteArray) -> Boolean)? = null

        override fun sendBinaryFrame(bytes: ByteArray): Boolean {
            if (!isOpen.get()) return false
            if (transientFailuresRemaining.getAndDecrement() > 0) {
                return false
            }
            val copy = bytes.copyOf()
            sentFrames.add(copy)
            if (dropChunkPredicate?.invoke(copy) == true) {
                return true
            }
            peer?.onBinaryFrameReceived?.invoke(copy)
            return true
        }

        override fun currentBufferedAmount(): Long = bufferedBytes.get()

        override fun isDataChannelOpen(): Boolean = isOpen.get()

        fun setBufferedAmount(amount: Long, emitFlow: Boolean = true) {
            bufferedBytes.set(amount)
            if (emitFlow) {
                _bufferedAmount.value = amount
            }
        }

        fun closeWithoutEmittingBufferFlow() {
            isOpen.set(false)
            onChannelClosed?.invoke()
        }

        fun closeNormally() {
            isOpen.set(false)
            setBufferedAmount(0L, emitFlow = true)
            onChannelClosed?.invoke()
        }
    }

    private data class PeerPair(
        val transportA: FakeDataChannelTransport,
        val transportB: FakeDataChannelTransport,
        val cryptoA: E2eeCryptoManager,
        val cryptoB: E2eeCryptoManager,
        val managerA: FileTransferManager,
        val managerB: FileTransferManager
    )

    private fun createConnectedPeers(): PeerPair {
        val cryptoA = E2eeCryptoManager()
        val cryptoB = E2eeCryptoManager()
        val (pubA, saltA) = cryptoA.initializeSession(generateSalt = true)
        val (pubB, _) = cryptoB.initializeSession(generateSalt = false)
        cryptoB.deriveSharedKey(pubA, saltA)
        cryptoA.deriveSharedKey(pubB, null)

        val transportA = FakeDataChannelTransport()
        val transportB = FakeDataChannelTransport()
        transportA.peer = transportB
        transportB.peer = transportA

        val managerA = FileTransferManager(context, transportA, cryptoA, peerADownloadDir)
        val managerB = FileTransferManager(context, transportB, cryptoB, peerBDownloadDir)
        return PeerPair(transportA, transportB, cryptoA, cryptoB, managerA, managerB)
    }

    private fun createTestFile(name: String, sizeBytes: Int, seed: Int = 42): Pair<File, ByteArray> {
        val data = Random(seed).nextBytes(sizeBytes)
        val file = File(sourceDir, name)
        file.writeBytes(data)
        return file to data
    }

    private fun File.toShareableItem(
        reportedSize: Long = length(),
        mimeType: String = "application/octet-stream"
    ): ShareableItem = ShareableItem(
        id = "item_${name}_${System.nanoTime()}",
        name = name,
        uri = Uri.fromFile(this),
        sizeBytes = reportedSize,
        mimeType = mimeType,
        category = MediaCategory.DOCS,
        apkFilePath = absolutePath
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun rapidMultiChunkTransferPreservesStrictOrderAndByteIntegrity() = runBlocking {
        val peers = createConnectedPeers()
        // 3 MB file (~48-96 chunks) + burst of 4 additional files to stress receiver ordering
        val files = listOf(
            createTestFile("large_payload.bin", 3 * 1024 * 1024 + 137, seed = 1),
            createTestFile("photo_1.jpg", 250 * 1024 + 19, seed = 2),
            createTestFile("photo_2.jpg", 512 * 1024 + 3, seed = 3),
            createTestFile("doc_3.pdf", 180 * 1024 + 77, seed = 4),
            createTestFile("tiny.txt", 17, seed = 5)
        )

        peers.managerA.enqueueFilesToSend(files.map { it.first.toShareableItem() })

        withTimeout(15_000L) {
            peers.managerA.transfers.first { list ->
                list.size == files.size && list.all { it.status == TransferStatus.COMPLETED }
            }
            peers.managerB.transfers.first { list ->
                list.size == files.size && list.all { it.status == TransferStatus.COMPLETED }
            }
        }

        val failedOnB = peers.managerB.transfers.value.filter { it.status == TransferStatus.FAILED }
        assertTrue("Expected zero failed transfers on receiver, got: $failedOnB", failedOnB.isEmpty())

        for ((srcFile, srcBytes) in files) {
            val received = File(peerBDownloadDir, srcFile.name)
            assertTrue("Missing received file ${srcFile.name}", received.exists())
            assertEquals("SHA-256 mismatch for ${srcFile.name}", sha256(srcBytes), sha256(received.readBytes()))
        }
    }

    @Test
    fun everyEncryptedWireFrameStaysWithin64KiBSctpLimit() = runBlocking {
        val peers = createConnectedPeers()
        val (srcFile, _) = createTestFile("sctp_limit_check.bin", 256 * 1024, seed = 99)

        peers.managerA.enqueueFilesToSend(listOf(srcFile.toShareableItem()))

        withTimeout(10_000L) {
            peers.managerB.transfers.first { list ->
                list.size == 1 && list.first().status == TransferStatus.COMPLETED
            }
        }

        val maxFrame = peers.transportA.sentFrames.maxOf { it.size }
        assertTrue(
            "Wire frame exceeded 64 KiB (65536 B) SCTP safe boundary: max was $maxFrame bytes",
            maxFrame <= 65_536
        )
    }

    @Test
    fun backpressureDoesNotDeadlockWhenChannelClosesMidTransfer() = runBlocking {
        val peers = createConnectedPeers()
        val (srcFile, _) = createTestFile("backpressure_close.bin", 512 * 1024, seed = 7)

        // Simulate WebRTC send buffer already over 1 MB high-water mark
        peers.transportA.setBufferedAmount(2_000_000L, emitFlow = true)

        peers.managerA.enqueueFilesToSend(listOf(srcFile.toShareableItem()))

        // Let sender enter awaitBackpressureIfNeeded()
        delay(200L)

        // Channel drops abruptly WITHOUT WebRTC firing onBufferedAmountChange
        peers.transportA.closeWithoutEmittingBufferFlow()

        // Must NOT deadlock; transfer must transition to FAILED promptly
        withTimeout(4_000L) {
            peers.managerA.transfers.first { list ->
                list.size == 1 && list.first().status == TransferStatus.FAILED
            }
        }

        // Now reopen channel and verify send worker is STILL alive (not stuck forever)
        peers.transportA.isOpen.set(true)
        peers.transportA.setBufferedAmount(0L, emitFlow = true)
        val (nextFile, nextBytes) = createTestFile("after_recovery.txt", 4096, seed = 8)
        peers.managerA.enqueueFilesToSend(listOf(nextFile.toShareableItem()))

        withTimeout(5_000L) {
            peers.managerB.transfers.first { list ->
                list.any { it.fileName == "after_recovery.txt" && it.status == TransferStatus.COMPLETED }
            }
        }
        assertArrayEquals(nextBytes, File(peerBDownloadDir, "after_recovery.txt").readBytes())
    }

    @Test
    fun truncatedFileMissingChunksIsRejectedOnFileEnd() = runBlocking {
        val peers = createConnectedPeers()
        val (srcFile, _) = createTestFile("truncated.bin", 200 * 1024, seed = 11)

        // Drop the 2nd encrypted file chunk (chunkIndex == 1)
        val chunkCounter = AtomicInteger(0)
        peers.transportA.dropChunkPredicate = { rawFrame ->
            if (rawFrame.isNotEmpty() && rawFrame[0] == E2eeCryptoManager.FRAME_TYPE_FILE_CHUNK) {
                chunkCounter.getAndIncrement() == 1
            } else {
                false
            }
        }

        peers.managerA.enqueueFilesToSend(listOf(srcFile.toShareableItem()))

        withTimeout(8_000L) {
            peers.managerB.transfers.first { list ->
                list.size == 1 && (list.first().status == TransferStatus.FAILED || list.first().status == TransferStatus.COMPLETED)
            }
        }

        val recvItem = peers.managerB.transfers.value.first()
        assertEquals(
            "Receiver must reject truncated file with missing chunks instead of marking COMPLETED",
            TransferStatus.FAILED,
            recvItem.status
        )
    }

    @Test
    fun truncatedLastChunkBeforeFileEndIsRejected() = runBlocking {
        val peers = createConnectedPeers()
        val fileId = "trunc_tail_1"
        val startEnc = peers.cryptoA.encryptControlJson(
            """{"action":"FILE_START","fileId":"$fileId","fileName":"tail.bin","mimeType":"application/octet-stream","fileSize":65536}"""
        )
        val chunk0Enc = peers.cryptoA.encryptFileChunk(fileId, 0, ByteArray(32 * 1024) { 7 })
        // Skip chunk 1 and send FILE_END claiming totalChunks = 2
        val endEnc = peers.cryptoA.encryptControlJson(
            """{"action":"FILE_END","fileId":"$fileId","totalChunks":2}"""
        )

        peers.transportB.onBinaryFrameReceived?.invoke(startEnc)
        peers.transportB.onBinaryFrameReceived?.invoke(chunk0Enc)
        peers.transportB.onBinaryFrameReceived?.invoke(endEnc)

        withTimeout(5_000L) {
            peers.managerB.transfers.first { list ->
                list.size == 1 && (list.first().status == TransferStatus.FAILED || list.first().status == TransferStatus.COMPLETED)
            }
        }

        assertEquals(TransferStatus.FAILED, peers.managerB.transfers.value.first().status)
        assertTrue("Partial failed file should be deleted", !File(peerBDownloadDir, "tail.bin").exists())
    }

    @Test
    fun duplicateFileIdStartFrameDoesNotCreateDuplicateTransferEntries() = runBlocking {
        val peers = createConnectedPeers()
        val startJson = """{"action":"FILE_START","fileId":"dup_id_1","fileName":"report.pdf","mimeType":"application/pdf","fileSize":1024}"""
        val encStart1 = peers.cryptoA.encryptControlJson(startJson)
        val encStart2 = peers.cryptoA.encryptControlJson(startJson)

        peers.transportB.onBinaryFrameReceived?.invoke(encStart1)
        peers.transportB.onBinaryFrameReceived?.invoke(encStart2)
        delay(300L)

        val ids = peers.managerB.transfers.value.map { it.fileId }
        assertEquals("Duplicate fileId entries would crash Compose LazyColumn keys!", ids.distinct().size, ids.size)
    }

    @Test
    fun unknownFileSizeZeroDoesNotFloodUiUpdatesPerChunk() = runBlocking {
        val peers = createConnectedPeers()
        val (srcFile, srcBytes) = createTestFile("saf_unknown_size.bin", 512 * 1024, seed = 15)

        val emissionsA = AtomicInteger(0)
        val collectorA = launch(Dispatchers.Default) {
            peers.managerA.transfers.collect { emissionsA.incrementAndGet() }
        }
        val emissionsB = AtomicInteger(0)
        val collectorB = launch(Dispatchers.Default) {
            peers.managerB.transfers.collect { emissionsB.incrementAndGet() }
        }

        // SAF DocumentProviders often report size = 0L even when file has 512 KB
        peers.managerA.enqueueFilesToSend(listOf(srcFile.toShareableItem(reportedSize = 0L)))

        withTimeout(10_000L) {
            peers.managerB.transfers.first { list ->
                list.size == 1 && list.first().status == TransferStatus.COMPLETED
            }
        }
        collectorA.cancel()
        collectorB.cancel()

        val received = File(peerBDownloadDir, srcFile.name)
        assertArrayEquals(srcBytes, received.readBytes())
        // 512 KB is 16+ chunks; throttled emissions should be well under 10 (not 18+ per-chunk floods)
        assertTrue(
            "Sender emitted ${emissionsA.get()} updates for unknown-size file (expected throttled <= 10)",
            emissionsA.get() <= 10
        )
        assertTrue(
            "Receiver emitted ${emissionsB.get()} updates for unknown-size file (expected throttled <= 10)",
            emissionsB.get() <= 10
        )
    }

    @Test
    fun bidirectionalConcurrentTransfersPreserveIntegrity() = runBlocking {
        val peers = createConnectedPeers()
        val (fileAtoB, bytesAtoB) = createTestFile("from_host.bin", 1024 * 1024 + 55, seed = 21)
        val (fileBtoA, bytesBtoA) = createTestFile("from_joiner.bin", 1024 * 1024 + 99, seed = 22)

        val sendA = async { peers.managerA.enqueueFilesToSend(listOf(fileAtoB.toShareableItem())) }
        val sendB = async { peers.managerB.enqueueFilesToSend(listOf(fileBtoA.toShareableItem())) }
        sendA.await()
        sendB.await()

        withTimeout(15_000L) {
            peers.managerA.transfers.first { list ->
                list.any { it.direction == TransferDirection.SENDING && it.status == TransferStatus.COMPLETED } &&
                    list.any { it.direction == TransferDirection.RECEIVING && it.status == TransferStatus.COMPLETED }
            }
            peers.managerB.transfers.first { list ->
                list.any { it.direction == TransferDirection.SENDING && it.status == TransferStatus.COMPLETED } &&
                    list.any { it.direction == TransferDirection.RECEIVING && it.status == TransferStatus.COMPLETED }
            }
        }

        assertEquals(sha256(bytesAtoB), sha256(File(peerBDownloadDir, fileAtoB.name).readBytes()))
        assertEquals(sha256(bytesBtoA), sha256(File(peerADownloadDir, fileBtoA.name).readBytes()))
    }

    @Test
    fun zeroByteFileTransfersCleanly() = runBlocking {
        val peers = createConnectedPeers()
        val (emptyFile, _) = createTestFile("empty.txt", 0, seed = 33)

        peers.managerA.enqueueFilesToSend(listOf(emptyFile.toShareableItem()))

        withTimeout(5_000L) {
            peers.managerA.transfers.first { list ->
                list.size == 1 && list.first().status == TransferStatus.COMPLETED
            }
            peers.managerB.transfers.first { list ->
                list.size == 1 && list.first().status == TransferStatus.COMPLETED
            }
        }

        val received = File(peerBDownloadDir, "empty.txt")
        assertTrue(received.exists())
        assertEquals(0L, received.length())
    }

    @Test
    fun transientSendFailureRetriesBeforeFailing() = runBlocking {
        val peers = createConnectedPeers()
        val (srcFile, srcBytes) = createTestFile("retry_test.bin", 128 * 1024, seed = 44)

        // Simulate 2 transient dc.send() false returns (e.g., brief SCTP buffer spike) while channel stays open
        peers.transportA.transientFailuresRemaining.set(2)

        peers.managerA.enqueueFilesToSend(listOf(srcFile.toShareableItem()))

        withTimeout(10_000L) {
            peers.managerB.transfers.first { list ->
                list.size == 1 && list.first().status == TransferStatus.COMPLETED
            }
        }

        assertEquals(sha256(srcBytes), sha256(File(peerBDownloadDir, srcFile.name).readBytes()))
    }

    @Test
    fun resetDrainsStaleQueuedFilesSoTheyDoNotLeakToNextSession() = runBlocking {
        val peers = createConnectedPeers()
        val (f1, _) = createTestFile("stale1.bin", 512 * 1024, seed = 51)
        val (f2, _) = createTestFile("stale2.bin", 512 * 1024, seed = 52)
        val (f3, _) = createTestFile("stale3.bin", 512 * 1024, seed = 53)

        // Hold backpressure so f1 pauses and f2, f3 stay in sendQueue
        peers.transportA.setBufferedAmount(2_000_000L, emitFlow = true)
        peers.managerA.enqueueFilesToSend(listOf(f1.toShareableItem(), f2.toShareableItem(), f3.toShareableItem()))
        delay(150L)

        // End session
        peers.transportA.closeNormally()
        peers.managerA.reset()
        peers.managerB.reset()
        delay(300L)

        // Reopen new session
        peers.transportA.isOpen.set(true)
        peers.transportB.isOpen.set(true)
        delay(300L)

        assertTrue(
            "Stale queued files leaked into new session: ${peers.managerB.transfers.value}",
            peers.managerB.transfers.value.isEmpty()
        )
    }
}
