package com.example

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.chat.ChatMessage
import com.example.chat.ChatMsgPayload
import com.example.chat.ChatSkin
import com.example.chat.ChatStatePayload
import com.example.crypto.E2eeCryptoManager
import com.example.transfer.FileTransferManager
import com.example.transfer.MediaCategory
import com.example.transfer.ShareableItem
import com.example.transfer.TransferDirection
import com.example.transfer.TransferItem
import com.example.transfer.TransferStatus
import com.example.ui.MediaLibraryState
import com.example.ui.screens.FileSharingScreen
import com.example.ui.screens.chat.ChatTabScreen
import com.example.ui.theme.BeamDropTheme
import com.example.webrtc.DataChannelTransport
import com.example.webrtc.PeerRole
import com.example.webrtc.WebRtcConnectionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.AEADBadTagException
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class P2pChatProtocolAndUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "beamdrop_chat_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    private class InMemoryTransport : DataChannelTransport {
        private val _bufferedAmount = MutableStateFlow(0L)
        override val bufferedAmountFlow: StateFlow<Long> = _bufferedAmount.asStateFlow()
        override var onBinaryFrameReceived: ((ByteArray) -> Unit)? = null
        override var onChannelClosed: (() -> Unit)? = null

        var peer: InMemoryTransport? = null
        val isOpen = AtomicBoolean(true)
        val sentFrames = CopyOnWriteArrayList<ByteArray>()

        override fun sendBinaryFrame(bytes: ByteArray): Boolean {
            if (!isOpen.get()) return false
            val copy = bytes.copyOf()
            sentFrames.add(copy)
            peer?.onBinaryFrameReceived?.invoke(copy)
            return true
        }

        override fun currentBufferedAmount(): Long = 0L
        override fun isDataChannelOpen(): Boolean = isOpen.get()
    }

    private fun establishPairedCrypto(): Pair<E2eeCryptoManager, E2eeCryptoManager> {
        val hostCrypto = E2eeCryptoManager()
        val peerCrypto = E2eeCryptoManager()
        val (hostPub, salt) = hostCrypto.initializeSession(generateSalt = true)
        val (peerPub, _) = peerCrypto.initializeSession(generateSalt = false)
        hostCrypto.deriveSharedKey(peerPub, salt)
        peerCrypto.deriveSharedKey(hostPub, salt)
        return hostCrypto to peerCrypto
    }

    @Test
    fun chatFrames0x04And0x05EncryptDecryptAndRejectTampering() {
        val (senderCrypto, receiverCrypto) = establishPairedCrypto()

        val msgPayload = ChatMsgPayload(
            id = "m_101",
            text = "Hello over encrypted WebRTC DataChannel!",
            timestamp = 1730000000000L,
            replyToText = "Previous line"
        )
        val rawMsgFrame = senderCrypto.encryptChatMessageJson(msgPayload.toJson())
        assertEquals(E2eeCryptoManager.FRAME_TYPE_CHAT_MSG, rawMsgFrame[0])

        val decodedMsg = receiverCrypto.decryptFrame(rawMsgFrame)
        assertTrue(decodedMsg is E2eeCryptoManager.DecryptedFrame.ChatMessageFrame)
        val parsedMsg = ChatMsgPayload.fromJson((decodedMsg as E2eeCryptoManager.DecryptedFrame.ChatMessageFrame).json)
        assertEquals(msgPayload, parsedMsg)

        // Flip frame type byte to 0x05 -> AAD mismatch MUST throw AEADBadTagException
        val tamperedType = rawMsgFrame.copyOf().apply { this[0] = E2eeCryptoManager.FRAME_TYPE_CHAT_STATE }
        try {
            receiverCrypto.decryptFrame(tamperedType)
            fail("Expected AEADBadTagException when frame type byte is tampered")
        } catch (_: AEADBadTagException) {
            // expected
        }

        val statePayload = ChatStatePayload(isTyping = true, readMessageId = "m_101")
        val rawStateFrame = senderCrypto.encryptChatStateJson(statePayload.toJson())
        assertEquals(E2eeCryptoManager.FRAME_TYPE_CHAT_STATE, rawStateFrame[0])

        val decodedState = receiverCrypto.decryptFrame(rawStateFrame)
        assertTrue(decodedState is E2eeCryptoManager.DecryptedFrame.ChatStateFrame)
        val parsedState = ChatStatePayload.fromJson((decodedState as E2eeCryptoManager.DecryptedFrame.ChatStateFrame).json)
        assertEquals(statePayload, parsedState)
    }

    @Test
    fun priorityChatMultiplexesCleanlyDuringActiveFileTransfer() = runBlocking {
        val (cryptoA, cryptoB) = establishPairedCrypto()
        val transportA = InMemoryTransport()
        val transportB = InMemoryTransport()
        transportA.peer = transportB
        transportB.peer = transportA

        val downloadDirA = File(tempRoot, "dlA").apply { mkdirs() }
        val downloadDirB = File(tempRoot, "dlB").apply { mkdirs() }
        val managerA = FileTransferManager(context, transportA, cryptoA, downloadDirA)
        val managerB = FileTransferManager(context, transportB, cryptoB, downloadDirB)

        val receivedChat = CompletableDeferred<ChatMsgPayload>()
        val receivedState = CompletableDeferred<ChatStatePayload>()
        managerB.onChatMessageReceived = { receivedChat.complete(it) }
        managerB.onChatStateReceived = { receivedState.complete(it) }

        // Create a 384 KiB file (12 encrypted chunks) and start transferring
        val payloadBytes = Random(42).nextBytes(384 * 1024)
        val srcFile = File(tempRoot, "sample_archive.bin").apply { writeBytes(payloadBytes) }
        val item = ShareableItem(
            id = "doc_1",
            name = srcFile.name,
            sizeBytes = payloadBytes.size.toLong(),
            mimeType = "application/octet-stream",
            uri = Uri.fromFile(srcFile),
            category = MediaCategory.DOCS,
            apkFilePath = srcFile.absolutePath
        )

        val queued = managerA.enqueueFilesToSend(listOf(item))
        assertEquals(1, queued.size)

        // Immediately send 0x04 CHAT_MSG and 0x05 CHAT_STATE while file chunks are streaming
        val sentMsg = ChatMsgPayload(
            id = "chat_priority_1",
            text = "Sending archive now!",
            timestamp = System.currentTimeMillis(),
            fileId = queued.first().fileId,
            fileName = srcFile.name,
            fileSize = payloadBytes.size.toLong()
        )
        assertTrue(managerA.sendPriorityChatMessage(sentMsg))
        assertTrue(managerA.sendPriorityChatState(ChatStatePayload(isTyping = true, readMessageId = "prev_99")))

        val gotMsg = withTimeout(5_000L) { receivedChat.await() }
        val gotState = withTimeout(5_000L) { receivedState.await() }
        assertEquals(sentMsg, gotMsg)
        assertTrue(gotState.isTyping)
        assertEquals("prev_99", gotState.readMessageId)

        // Verify the concurrent file transfer also completes bit-for-bit intact
        withTimeout(10_000L) {
            managerB.transfers.first { list ->
                list.any { it.fileName == srcFile.name && it.status == TransferStatus.COMPLETED }
            }
        }
        val savedFile = File(downloadDirB, srcFile.name)
        assertTrue("Expected received file to exist", savedFile.exists())
        assertArrayEquals(payloadBytes, savedFile.readBytes())
    }

    @Test
    fun chatTabScreenMorphsAcrossAllFiveSkinsViaTopBarDropdown() {
        var activeSkin by mutableStateOf(ChatSkin.BEAMDROP_NATIVE)
        val sentTexts = mutableListOf<String>()
        val sampleMessages = listOf(
            ChatMessage(
                id = "m1",
                text = "Hey! Ready for the photos?",
                timestamp = 1730000000000L,
                isFromMe = false
            ),
            ChatMessage(
                id = "m2",
                text = "Sending now!",
                timestamp = 1730000060000L,
                isFromMe = true,
                replyToText = "Hey! Ready for the photos?",
                isRead = true,
                attachedFileId = "f_inline_1",
                attachedFileName = "trip_notes.pdf",
                attachedFileSize = 204_800L
            )
        )
        val sampleTransfers = listOf(
            TransferItem(
                fileId = "f_inline_1",
                fileName = "trip_notes.pdf",
                mimeType = "application/pdf",
                totalBytes = 204_800L,
                transferredBytes = 102_400L,
                direction = TransferDirection.SENDING,
                status = TransferStatus.IN_PROGRESS,
                speedBytesPerSec = 512_000L
            )
        )

        composeRule.setContent {
            BeamDropTheme {
                ChatTabScreen(
                    messages = sampleMessages,
                    transfers = sampleTransfers,
                    chatSkin = activeSkin,
                    isPeerTyping = true,
                    replyingTo = sampleMessages.first(),
                    safetyFingerprint = "A1B2-C3D4",
                    isConnected = true,
                    clearChatOnDisconnect = true,
                    onSelectChatSkin = { activeSkin = it },
                    onToggleClearOnDisconnect = {},
                    onClearChatNow = {},
                    onInputChanged = {},
                    onSendMessage = { sentTexts.add(it) },
                    onSetReplyingTo = {},
                    onAttachFilesClick = {},
                    onOpenTransfers = {}
                )
            }
        }

        // Verify reply bar, inline file card, and peer typing indicator render
        composeRule.onNodeWithTag("chat_reply_preview_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_inline_file_card").assertIsDisplayed()
        composeRule.onNodeWithTag("peer_typing_indicator").assertIsDisplayed()

        // Switch through all 5 skins via the top-bar dropdown menu
        for (skin in ChatSkin.entries) {
            composeRule.onNodeWithTag("chat_skin_dropdown_button").performClick()
            composeRule.onNodeWithTag("chat_skin_option_${skin.name.lowercase()}").performClick()
            composeRule.waitForIdle()
            assertEquals(skin, activeSkin)

            when (skin) {
                ChatSkin.GUILD_DARK -> {
                    composeRule.onNodeWithText("# p2p-direct").assertIsDisplayed()
                }
                ChatSkin.CLEAN_PILL -> {
                    composeRule.onNodeWithTag("imessage_delivery_status", useUnmergedTree = true).assertIsDisplayed()
                }
                else -> {
                    composeRule.onNodeWithText("Encrypted P2P Chat").assertIsDisplayed()
                }
            }
        }

        // Compose and send a message
        composeRule.onNodeWithTag("chat_message_input").performTextInput("Looks awesome!")
        composeRule.onNodeWithTag("chat_send_button").performClick()
        assertEquals(listOf("Looks awesome!"), sentTexts)
    }

    @Test
    fun fileSharingScreenShowsChatTabWithUnreadBadgeWhenBrowsingFiles() {
        var chatVisibleCallback: Boolean? = null

        composeRule.setContent {
            BeamDropTheme {
                FileSharingScreen(
                    connectionState = WebRtcConnectionState.Connected(PeerRole.HOST, "DEAD-BEEF"),
                    mediaState = MediaLibraryState(),
                    selectedItems = emptyMap(),
                    transfers = emptyList(),
                    showTransfersSheet = false,
                    chatMessages = emptyList(),
                    chatSkin = ChatSkin.CLASSIC_GREEN,
                    unreadChatCount = 4,
                    isPeerTyping = false,
                    replyingToMessage = null,
                    onChatTabVisibilityChanged = { chatVisibleCallback = it },
                    onToggleItem = {},
                    onClearSelection = {},
                    onSendSelected = {},
                    onRefreshMedia = {},
                    onSystemFilesPicked = { _, _ -> },
                    onSetTransfersSheetVisible = {},
                    onClearCompletedTransfers = {},
                    onDisconnect = {}
                )
            }
        }

        // Initially on Chat tab (page 0)
        composeRule.waitForIdle()
        assertEquals(true, chatVisibleCallback)
        composeRule.onNodeWithTag("tab_chat").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_tab_root").assertIsDisplayed()

        // Switch to Images tab -> unread chat badge should now appear on Chat tab
        composeRule.onNodeWithTag("tab_images").performClick()
        composeRule.waitForIdle()
        assertEquals(false, chatVisibleCallback)
        composeRule.onNodeWithTag("chat_tab_unread_badge", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("4", useUnmergedTree = true).assertIsDisplayed()
    }
}
