package com.example.ui

import android.app.Application
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.chat.ChatMessage
import com.example.chat.ChatMsgPayload
import com.example.chat.ChatSkin
import com.example.chat.ChatStatePayload
import com.example.data.MediaRepository
import com.example.data.SettingsRepository
import com.example.data.SignalingSettings
import com.example.service.P2pSessionController
import com.example.service.TransferForegroundService
import com.example.signaling.IceCandidatePayload
import com.example.signaling.NtfySignalingClient
import com.example.signaling.SignalType
import com.example.signaling.SignalingEnvelope
import com.example.signaling.SseEvent
import com.example.transfer.MediaCategory
import com.example.transfer.ShareableItem
import com.example.transfer.TransferItem
import com.example.webrtc.WebRtcConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.util.UUID

enum class AppScreen {
    HOME,
    PIN_HOST,
    PIN_JOIN,
    HOST_QR,
    HOST_SCAN_ANSWER,
    JOIN_SCAN_OFFER,
    JOIN_QR,
    CONNECTED_SHARE
}

enum class PinPairingPhase {
    IDLE,
    WAITING_FOR_PEER,
    PIN_MATCHED,
    ICE_PUNCHING,
    TUNNEL_READY,
    TIMEOUT,
    ERROR
}

data class PinPairingState(
    val pin: String = "",
    val phase: PinPairingPhase = PinPairingPhase.IDLE,
    val matchLatencyMs: Long? = null,
    val totalLatencyMs: Long? = null,
    val iceCandidatesSent: Int = 0,
    val safetyFingerprint: String = "",
    val errorMessage: String? = null
)

data class MediaLibraryState(
    val images: List<ShareableItem> = emptyList(),
    val videos: List<ShareableItem> = emptyList(),
    val apks: List<ShareableItem> = emptyList(),
    val docs: List<ShareableItem> = emptyList(),
    val audio: List<ShareableItem> = emptyList(),
    val isLoading: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "MainViewModel"
        private const val HOST_PAIRING_TIMEOUT_MS = 120_000L
        private const val JOIN_PAIRING_TIMEOUT_MS = 45_000L
        private const val HELLO_RETRY_DELAY_MS = 2_000L
        private const val TUNNEL_READY_FLASH_MS = 220L
        private const val LOCAL_TYPING_IDLE_MS = 2_500L
        private const val PEER_TYPING_TIMEOUT_MS = 4_500L
    }

    private val appContext = application.applicationContext
    private val mediaRepository = MediaRepository(appContext)
    private val settingsRepository = SettingsRepository(appContext)
    private val ntfyClient = NtfySignalingClient()
    private val secureRandom = SecureRandom()

    val connectionState: StateFlow<WebRtcConnectionState>
    val transfers: StateFlow<List<TransferItem>>

    val settings: StateFlow<SignalingSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SignalingSettings()
    )

    val chatSkin: StateFlow<ChatSkin> = settingsRepository.chatSkinFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ChatSkin.BEAMDROP_NATIVE
    )

    val clearChatOnDisconnect: StateFlow<Boolean> = settingsRepository.clearChatOnDisconnectFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = true
    )

    private val _currentScreen = MutableStateFlow(AppScreen.HOME)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val _pinPairingState = MutableStateFlow(PinPairingState())
    val pinPairingState: StateFlow<PinPairingState> = _pinPairingState.asStateFlow()

    private val _mediaState = MutableStateFlow(MediaLibraryState())
    val mediaState: StateFlow<MediaLibraryState> = _mediaState.asStateFlow()

    private val _selectedItems = MutableStateFlow<Map<String, ShareableItem>>(emptyMap())
    val selectedItems: StateFlow<Map<String, ShareableItem>> = _selectedItems.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _showTransfersSheet = MutableStateFlow(false)
    val showTransfersSheet: StateFlow<Boolean> = _showTransfersSheet.asStateFlow()

    // --- Real-Time Encrypted P2P Chat State ---
    private val _chatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages.asStateFlow()

    private val _unreadChatCount = MutableStateFlow(0)
    val unreadChatCount: StateFlow<Int> = _unreadChatCount.asStateFlow()

    private val _isPeerTyping = MutableStateFlow(false)
    val isPeerTyping: StateFlow<Boolean> = _isPeerTyping.asStateFlow()

    private val _replyingToMessage = MutableStateFlow<ChatMessage?>(null)
    val replyingToMessage: StateFlow<ChatMessage?> = _replyingToMessage.asStateFlow()

    @Volatile
    private var isChatTabVisible: Boolean = false
    private var lastReadReceiptSentId: String? = null
    private var localTypingActive: Boolean = false
    private var localTypingStopJob: Job? = null
    private var peerTypingTimeoutJob: Job? = null

    private var signalingJob: Job? = null
    private var prewarmedJoinPubKey: String? = null

    @Volatile
    private var activeHandshakeStartMs: Long = 0L

    init {
        P2pSessionController.init(appContext)
        connectionState = P2pSessionController.webRtcManager.connectionState
        transfers = P2pSessionController.fileTransferManager.transfers
        bindChatCallbacks()
        observeConnectionForAutoNavigation()
    }

    private fun bindChatCallbacks() {
        P2pSessionController.fileTransferManager.onChatMessageReceived = { payload ->
            handleIncomingChatMessage(payload)
        }
        P2pSessionController.fileTransferManager.onChatStateReceived = { payload ->
            handleIncomingChatState(payload)
        }
    }

    private fun observeConnectionForAutoNavigation() {
        viewModelScope.launch {
            var wasConnected = false
            connectionState.collect { state ->
                if (state is WebRtcConnectionState.Connected) {
                    wasConnected = true
                    // Close OkHttp SSE signaling immediately so all file transfers run 100% P2P
                    cancelActiveSignaling()
                    val onPinScreen = _currentScreen.value == AppScreen.PIN_HOST ||
                        _currentScreen.value == AppScreen.PIN_JOIN
                    if (onPinScreen) {
                        val elapsedMs = if (activeHandshakeStartMs > 0L) {
                            (System.currentTimeMillis() - activeHandshakeStartMs).coerceAtLeast(1L)
                        } else {
                            null
                        }
                        _pinPairingState.update {
                            it.copy(
                                phase = PinPairingPhase.TUNNEL_READY,
                                totalLatencyMs = elapsedMs,
                                safetyFingerprint = state.safetyFingerprint
                            )
                        }
                        delay(TUNNEL_READY_FLASH_MS)
                    }
                    _pinPairingState.value = PinPairingState()
                    if (_currentScreen.value != AppScreen.CONNECTED_SHARE) {
                        _currentScreen.value = AppScreen.CONNECTED_SHARE
                        refreshAllMedia()
                    }
                } else if (wasConnected && (state is WebRtcConnectionState.Error || state is WebRtcConnectionState.Idle)) {
                    wasConnected = false
                    handleChatDisconnectCleanup()
                }
            }
        }
    }

    // --- Real-Time Encrypted P2P Chat Actions ---

    fun setChatSkin(skin: ChatSkin) {
        viewModelScope.launch {
            settingsRepository.saveChatSkin(skin)
        }
    }

    fun setClearChatOnDisconnect(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.saveClearChatOnDisconnect(enabled)
        }
    }

    fun clearChatHistory() {
        _chatMessages.value = emptyList()
        _unreadChatCount.value = 0
        _replyingToMessage.value = null
        lastReadReceiptSentId = null
    }

    fun setReplyingToMessage(message: ChatMessage?) {
        _replyingToMessage.value = message
    }

    fun setChatTabVisible(visible: Boolean) {
        isChatTabVisible = visible
        if (visible) {
            _unreadChatCount.value = 0
            sendLatestReadReceiptIfNeeded()
        }
    }

    fun onChatInputChanged(draft: String) {
        if (connectionState.value !is WebRtcConnectionState.Connected) return
        val hasText = draft.isNotBlank()
        if (hasText) {
            if (!localTypingActive) {
                localTypingActive = true
                sendChatStateAsync(ChatStatePayload(isTyping = true))
            }
            localTypingStopJob?.cancel()
            localTypingStopJob = viewModelScope.launch {
                delay(LOCAL_TYPING_IDLE_MS)
                if (localTypingActive) {
                    localTypingActive = false
                    sendChatStateAsync(ChatStatePayload(isTyping = false))
                }
            }
        } else if (localTypingActive) {
            localTypingActive = false
            localTypingStopJob?.cancel()
            sendChatStateAsync(ChatStatePayload(isTyping = false))
        }
    }

    fun sendChatMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        if (connectionState.value !is WebRtcConnectionState.Connected) {
            showSnackbar("Peer is not connected")
            return
        }

        val replyTarget = _replyingToMessage.value
        val replyPreview = replyTarget?.let { msg ->
            msg.text.ifBlank { msg.attachedFileName ?: "Attachment" }.take(120)
        }
        val msgId = UUID.randomUUID().toString().replace("-", "").take(16)
        val now = System.currentTimeMillis()
        val payload = ChatMsgPayload(
            id = msgId,
            text = text,
            timestamp = now,
            replyToText = replyPreview
        )

        val localMessage = ChatMessage(
            id = msgId,
            text = text,
            timestamp = now,
            isFromMe = true,
            replyToText = replyPreview,
            isRead = false,
            isDelivered = true
        )

        _chatMessages.update { it + localMessage }
        _replyingToMessage.value = null

        localTypingStopJob?.cancel()
        val shouldClearTyping = localTypingActive
        localTypingActive = false

        viewModelScope.launch(Dispatchers.IO) {
            val sent = P2pSessionController.fileTransferManager.sendPriorityChatMessage(payload)
            if (!sent) {
                showSnackbar("Failed to deliver encrypted chat message")
            }
            if (shouldClearTyping) {
                P2pSessionController.fileTransferManager.sendPriorityChatState(
                    ChatStatePayload(isTyping = false)
                )
            }
        }
    }

    fun sendChatAttachedFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (connectionState.value !is WebRtcConnectionState.Connected) {
            showSnackbar("Peer is not connected")
            return
        }

        viewModelScope.launch {
            val resolved = mediaRepository.resolvePickedUris(uris, MediaCategory.DOCS)
            if (resolved.isEmpty()) return@launch

            val createdTransfers = P2pSessionController.fileTransferManager.enqueueFilesToSend(resolved)
            if (createdTransfers.isEmpty()) {
                showSnackbar("Tunnel not ready for file attachment")
                return@launch
            }

            val replyTarget = _replyingToMessage.value
            val replyPreview = replyTarget?.let { msg ->
                msg.text.ifBlank { msg.attachedFileName ?: "Attachment" }.take(120)
            }
            _replyingToMessage.value = null

            val newMessages = mutableListOf<ChatMessage>()
            val payloads = mutableListOf<ChatMsgPayload>()
            val baseTime = System.currentTimeMillis()

            createdTransfers.forEachIndexed { idx, transfer ->
                val msgId = "cf_${transfer.fileId}"
                val ts = baseTime + idx
                val payload = ChatMsgPayload(
                    id = msgId,
                    text = "",
                    timestamp = ts,
                    replyToText = if (idx == 0) replyPreview else null,
                    fileId = transfer.fileId,
                    fileName = transfer.fileName,
                    fileSize = transfer.totalBytes
                )
                payloads.add(payload)
                newMessages.add(
                    ChatMessage(
                        id = msgId,
                        text = "",
                        timestamp = ts,
                        isFromMe = true,
                        replyToText = if (idx == 0) replyPreview else null,
                        isRead = false,
                        isDelivered = true,
                        attachedFileId = transfer.fileId,
                        attachedFileName = transfer.fileName,
                        attachedFileSize = transfer.totalBytes
                    )
                )
            }

            _chatMessages.update { it + newMessages }

            launch(Dispatchers.IO) {
                payloads.forEach { payload ->
                    P2pSessionController.fileTransferManager.sendPriorityChatMessage(payload)
                }
            }
        }
    }

    private fun handleIncomingChatMessage(payload: ChatMsgPayload) {
        val incoming = ChatMessage(
            id = payload.id,
            text = payload.text,
            timestamp = payload.timestamp,
            isFromMe = false,
            replyToText = payload.replyToText,
            isRead = isChatTabVisible,
            isDelivered = true,
            attachedFileId = payload.fileId,
            attachedFileName = payload.fileName,
            attachedFileSize = payload.fileSize
        )

        _chatMessages.update { existing ->
            if (existing.any { it.id == incoming.id }) existing else existing + incoming
        }

        // Peer finished composing once message lands
        peerTypingTimeoutJob?.cancel()
        _isPeerTyping.value = false

        if (isChatTabVisible) {
            lastReadReceiptSentId = incoming.id
            sendChatStateAsync(ChatStatePayload(isTyping = localTypingActive, readMessageId = incoming.id))
        } else {
            _unreadChatCount.update { it + 1 }
        }
    }

    private fun handleIncomingChatState(payload: ChatStatePayload) {
        _isPeerTyping.value = payload.isTyping
        peerTypingTimeoutJob?.cancel()
        if (payload.isTyping) {
            peerTypingTimeoutJob = viewModelScope.launch {
                delay(PEER_TYPING_TIMEOUT_MS)
                _isPeerTyping.value = false
            }
        }

        val readId = payload.readMessageId
        if (!readId.isNullOrBlank()) {
            _chatMessages.update { messages ->
                val targetIndex = messages.indexOfLast { it.id == readId && it.isFromMe }
                if (targetIndex >= 0) {
                    messages.mapIndexed { idx, msg ->
                        if (idx <= targetIndex && msg.isFromMe && !msg.isRead) {
                            msg.copy(isRead = true)
                        } else {
                            msg
                        }
                    }
                } else {
                    messages
                }
            }
        }
    }

    private fun sendLatestReadReceiptIfNeeded() {
        val latestPeerMsgId = _chatMessages.value.lastOrNull { !it.isFromMe }?.id ?: return
        if (latestPeerMsgId == lastReadReceiptSentId) return
        lastReadReceiptSentId = latestPeerMsgId
        sendChatStateAsync(ChatStatePayload(isTyping = localTypingActive, readMessageId = latestPeerMsgId))
    }

    private fun sendChatStateAsync(payload: ChatStatePayload) {
        viewModelScope.launch(Dispatchers.IO) {
            P2pSessionController.fileTransferManager.sendPriorityChatState(payload)
        }
    }

    private fun handleChatDisconnectCleanup() {
        localTypingStopJob?.cancel()
        peerTypingTimeoutJob?.cancel()
        localTypingActive = false
        _isPeerTyping.value = false
        _replyingToMessage.value = null
        if (clearChatOnDisconnect.value) {
            clearChatHistory()
        }
    }

    // --- Settings Actions ---

    fun generateRandomTopicSecret(): String = settingsRepository.generateRandomSecret()

    fun saveSignalingSettings(
        topicSecret: String,
        ntfyServerUrl: String,
        onResult: (Boolean, String?) -> Unit
    ) {
        viewModelScope.launch {
            val result = settingsRepository.saveSettings(topicSecret, ntfyServerUrl)
            result.onSuccess {
                showSnackbar("Settings saved")
                onResult(true, null)
            }.onFailure { err ->
                onResult(false, err.message ?: "Invalid settings")
            }
        }
    }

    // --- Fast Sub-Second 4-Digit PIN Pairing via Trickle ICE + Shared HTTP/2 ntfy.sh ---

    fun startPinHostSession() {
        cancelActiveSignaling()
        prewarmedJoinPubKey = null
        activeHandshakeStartMs = 0L
        P2pSessionController.webRtcManager.disconnect()
        TransferForegroundService.start(appContext)

        val pin = "%04d".format(secureRandom.nextInt(10_000))
        val currentSettings = settings.value
        val topic = NtfySignalingClient.deriveTopic(currentSettings.topicSecret, pin)
        val localSenderId = UUID.randomUUID().toString()
        val (localPubKey, _) = P2pSessionController.cryptoManager.initializeSession(generateSalt = false)

        _currentScreen.value = AppScreen.PIN_HOST
        _pinPairingState.value = PinPairingState(
            pin = pin,
            phase = PinPairingPhase.WAITING_FOR_PEER
        )

        signalingJob = viewModelScope.launch {
            try {
                val completed = withTimeoutOrNull(HOST_PAIRING_TIMEOUT_MS) {
                    var activeNonce: String? = null
                    var answerApplied = false

                    ntfyClient.listenSse(
                        serverUrl = currentSettings.ntfyServerUrl,
                        topic = topic,
                        localSenderId = localSenderId
                    ).collect { event ->
                        when (event) {
                            is SseEvent.Connected -> {
                                if (activeNonce == null) {
                                    _pinPairingState.update { it.copy(phase = PinPairingPhase.WAITING_FOR_PEER) }
                                }
                            }

                            is SseEvent.Message -> {
                                val env = event.envelope
                                when (env.type) {
                                    SignalType.HELLO -> {
                                        if (activeNonce == null) {
                                            val helloArrivedMs = System.currentTimeMillis()
                                            activeHandshakeStartMs = helloArrivedMs
                                            activeNonce = env.nonce

                                            P2pSessionController.cryptoManager.deriveSharedKeyWithPinSecret(
                                                remotePublicKeyBase64 = env.pubKey,
                                                topicSecret = currentSettings.topicSecret,
                                                pin = pin,
                                                sessionNonceBase64 = env.nonce
                                            )
                                            val fp = P2pSessionController.cryptoManager.safetyFingerprint
                                            val matchMs = (System.currentTimeMillis() - helloArrivedMs).coerceAtLeast(1L)
                                            _pinPairingState.update {
                                                it.copy(
                                                    phase = PinPairingPhase.PIN_MATCHED,
                                                    matchLatencyMs = matchMs,
                                                    safetyFingerprint = fp
                                                )
                                            }

                                            val sessionNonceForIce = env.nonce
                                            val offerSdp = P2pSessionController.webRtcManager
                                                .createRawOfferForSignaling { candidate ->
                                                    if (connectionState.value is WebRtcConnectionState.Connected) return@createRawOfferForSignaling
                                                    launch(Dispatchers.IO) {
                                                        try {
                                                            val encryptedIce = P2pSessionController.cryptoManager
                                                                .encryptSignalingPayload(candidate.toJson(), "ICE")
                                                            ntfyClient.publishSignal(
                                                                serverUrl = currentSettings.ntfyServerUrl,
                                                                topic = topic,
                                                                envelope = SignalingEnvelope(
                                                                    type = SignalType.ICE,
                                                                    senderId = localSenderId,
                                                                    nonce = sessionNonceForIce,
                                                                    encryptedSdp = encryptedIce
                                                                )
                                                            )
                                                            _pinPairingState.update {
                                                                it.copy(iceCandidatesSent = it.iceCandidatesSent + 1)
                                                            }
                                                        } catch (e: Exception) {
                                                            Log.w(TAG, "Failed posting Host ICE candidate", e)
                                                        }
                                                    }
                                                }
                                                .getOrThrow()

                                            val encryptedOffer = P2pSessionController.cryptoManager
                                                .encryptSignalingPayload(offerSdp, "OFFER")

                                            ntfyClient.publishSignal(
                                                serverUrl = currentSettings.ntfyServerUrl,
                                                topic = topic,
                                                envelope = SignalingEnvelope(
                                                    type = SignalType.OFFER,
                                                    senderId = localSenderId,
                                                    pubKey = localPubKey,
                                                    nonce = env.nonce,
                                                    encryptedSdp = encryptedOffer
                                                )
                                            ).getOrThrow()

                                            _pinPairingState.update {
                                                it.copy(phase = PinPairingPhase.ICE_PUNCHING)
                                            }
                                        }
                                    }

                                    SignalType.ANSWER -> {
                                        if (!answerApplied && env.nonce == activeNonce && !env.encryptedSdp.isNullOrBlank()) {
                                            answerApplied = true
                                            val answerSdp = P2pSessionController.cryptoManager
                                                .decryptSignalingPayload(env.encryptedSdp, "ANSWER")
                                            P2pSessionController.webRtcManager
                                                .applyRawAnswerForSignaling(answerSdp)
                                                .getOrThrow()
                                        }
                                    }

                                    SignalType.ICE -> {
                                        if (env.nonce == activeNonce &&
                                            !env.encryptedSdp.isNullOrBlank() &&
                                            P2pSessionController.cryptoManager.isReady()
                                        ) {
                                            try {
                                                val jsonStr = P2pSessionController.cryptoManager
                                                    .decryptSignalingPayload(env.encryptedSdp, "ICE")
                                                val candidate = IceCandidatePayload.fromJson(jsonStr)
                                                P2pSessionController.webRtcManager.addRemoteIceCandidate(candidate)
                                            } catch (e: Exception) {
                                                Log.w(TAG, "Ignored invalid/stale remote ICE candidate", e)
                                            }
                                        }
                                    }

                                    SignalType.OFFER -> Unit
                                }
                            }
                        }
                    }
                }

                if (completed == null && connectionState.value !is WebRtcConnectionState.Connected) {
                    ntfyClient.closeActiveSse()
                    _pinPairingState.update {
                        it.copy(
                            phase = PinPairingPhase.TIMEOUT,
                            errorMessage = "Timed out waiting for peer. Check that both devices use the same Topic Secret."
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "PIN Host signaling error", e)
                ntfyClient.closeActiveSse()
                _pinPairingState.update {
                    it.copy(
                        phase = PinPairingPhase.ERROR,
                        errorMessage = e.message ?: "Signaling connection failed"
                    )
                }
            }
        }
    }

    fun openPinJoinScreen() {
        cancelActiveSignaling()
        prewarmedJoinPubKey = null
        activeHandshakeStartMs = 0L
        _pinPairingState.value = PinPairingState(phase = PinPairingPhase.IDLE)
        _currentScreen.value = AppScreen.PIN_JOIN
    }

    /**
     * Triggered as soon as 3 digits of the 4-digit PIN are entered on the Join screen.
     * Pre-creates the ephemeral ECDH P-256 keypair and WebRTC PeerConnection (`iceCandidatePoolSize = 2`)
     * so entering the 4th digit fires `POST HELLO` instantaneously.
     */
    fun prewarmJoinSession() {
        if (prewarmedJoinPubKey == null) {
            val (pubKey, _) = P2pSessionController.cryptoManager.initializeSession(generateSalt = false)
            prewarmedJoinPubKey = pubKey
        }
        P2pSessionController.webRtcManager.prewarmJoinPeerConnectionAsync()
    }

    fun connectWithPin(rawPin: String) {
        val cleanPin = rawPin.filter { it.isDigit() }.take(4)
        if (cleanPin.length != 4) {
            showSnackbar("Enter a 4-digit PIN")
            return
        }

        cancelActiveSignaling()
        TransferForegroundService.start(appContext)

        val currentSettings = settings.value
        val topic = NtfySignalingClient.deriveTopic(currentSettings.topicSecret, cleanPin)
        val localSenderId = UUID.randomUUID().toString()

        // Reuse the ECDH keypair & PeerConnection pre-warmed at digit #3 if available
        val reusedPubKey = prewarmedJoinPubKey
        prewarmedJoinPubKey = null
        val localPubKey = if (reusedPubKey != null) {
            reusedPubKey
        } else {
            P2pSessionController.webRtcManager.disconnect(preservePrewarmedJoinPc = true)
            P2pSessionController.cryptoManager.initializeSession(generateSalt = false).first
        }

        val nonceBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
        val sessionNonce = Base64.encodeToString(nonceBytes, Base64.NO_WRAP)

        val joinStartMs = System.currentTimeMillis()
        activeHandshakeStartMs = joinStartMs

        _pinPairingState.value = PinPairingState(
            pin = cleanPin,
            phase = PinPairingPhase.WAITING_FOR_PEER
        )

        signalingJob = viewModelScope.launch {
            var retryHelloJob: Job? = null
            try {
                val completed = withTimeoutOrNull(JOIN_PAIRING_TIMEOUT_MS) {
                    var handledOffer = false
                    val earlyRemoteIceEnvelopes = mutableListOf<SignalingEnvelope>()

                    val helloEnvelope = SignalingEnvelope(
                        type = SignalType.HELLO,
                        senderId = localSenderId,
                        pubKey = localPubKey,
                        nonce = sessionNonce
                    )

                    ntfyClient.listenSse(
                        serverUrl = currentSettings.ntfyServerUrl,
                        topic = topic,
                        localSenderId = localSenderId
                    ).collect { event ->
                        when (event) {
                            is SseEvent.Connected -> {
                                ntfyClient.publishSignal(
                                    serverUrl = currentSettings.ntfyServerUrl,
                                    topic = topic,
                                    envelope = helloEnvelope
                                ).getOrThrow()

                                // Re-send HELLO quickly if Host opened the screen a moment later
                                retryHelloJob?.cancel()
                                retryHelloJob = launch {
                                    delay(HELLO_RETRY_DELAY_MS)
                                    if (!handledOffer) {
                                        ntfyClient.publishSignal(
                                            serverUrl = currentSettings.ntfyServerUrl,
                                            topic = topic,
                                            envelope = helloEnvelope
                                        )
                                    }
                                }
                            }

                            is SseEvent.Message -> {
                                val env = event.envelope
                                when (env.type) {
                                    SignalType.OFFER -> {
                                        if (!handledOffer &&
                                            env.nonce == sessionNonce &&
                                            !env.encryptedSdp.isNullOrBlank()
                                        ) {
                                            handledOffer = true
                                            retryHelloJob?.cancel()

                                            val matchMs = (System.currentTimeMillis() - joinStartMs).coerceAtLeast(1L)

                                            P2pSessionController.cryptoManager.deriveSharedKeyWithPinSecret(
                                                remotePublicKeyBase64 = env.pubKey,
                                                topicSecret = currentSettings.topicSecret,
                                                pin = cleanPin,
                                                sessionNonceBase64 = sessionNonce
                                            )
                                            val fp = P2pSessionController.cryptoManager.safetyFingerprint

                                            val offerSdp = P2pSessionController.cryptoManager
                                                .decryptSignalingPayload(env.encryptedSdp, "OFFER")

                                            _pinPairingState.update {
                                                it.copy(
                                                    phase = PinPairingPhase.PIN_MATCHED,
                                                    matchLatencyMs = matchMs,
                                                    safetyFingerprint = fp
                                                )
                                            }

                                            // Queue any Host ICE candidates that raced ahead of OFFER
                                            for (earlyEnv in earlyRemoteIceEnvelopes) {
                                                val enc = earlyEnv.encryptedSdp ?: continue
                                                try {
                                                    val jsonStr = P2pSessionController.cryptoManager
                                                        .decryptSignalingPayload(enc, "ICE")
                                                    P2pSessionController.webRtcManager.addRemoteIceCandidate(
                                                        IceCandidatePayload.fromJson(jsonStr)
                                                    )
                                                } catch (_: Exception) {
                                                }
                                            }
                                            earlyRemoteIceEnvelopes.clear()

                                            val answerSdp = P2pSessionController.webRtcManager
                                                .createRawAnswerForSignaling(offerSdp) { candidate ->
                                                    if (connectionState.value is WebRtcConnectionState.Connected) return@createRawAnswerForSignaling
                                                    launch(Dispatchers.IO) {
                                                        try {
                                                            val encryptedIce = P2pSessionController.cryptoManager
                                                                .encryptSignalingPayload(candidate.toJson(), "ICE")
                                                            ntfyClient.publishSignal(
                                                                serverUrl = currentSettings.ntfyServerUrl,
                                                                topic = topic,
                                                                envelope = SignalingEnvelope(
                                                                    type = SignalType.ICE,
                                                                    senderId = localSenderId,
                                                                    nonce = sessionNonce,
                                                                    encryptedSdp = encryptedIce
                                                                )
                                                            )
                                                            _pinPairingState.update {
                                                                it.copy(iceCandidatesSent = it.iceCandidatesSent + 1)
                                                            }
                                                        } catch (e: Exception) {
                                                            Log.w(TAG, "Failed posting Joiner ICE candidate", e)
                                                        }
                                                    }
                                                }
                                                .getOrThrow()

                                            val encryptedAnswer = P2pSessionController.cryptoManager
                                                .encryptSignalingPayload(answerSdp, "ANSWER")

                                            ntfyClient.publishSignal(
                                                serverUrl = currentSettings.ntfyServerUrl,
                                                topic = topic,
                                                envelope = SignalingEnvelope(
                                                    type = SignalType.ANSWER,
                                                    senderId = localSenderId,
                                                    pubKey = localPubKey,
                                                    nonce = sessionNonce,
                                                    encryptedSdp = encryptedAnswer
                                                )
                                            ).getOrThrow()

                                            _pinPairingState.update {
                                                it.copy(phase = PinPairingPhase.ICE_PUNCHING)
                                            }
                                        }
                                    }

                                    SignalType.ICE -> {
                                        if (env.nonce == sessionNonce && !env.encryptedSdp.isNullOrBlank()) {
                                            if (!handledOffer) {
                                                earlyRemoteIceEnvelopes.add(env)
                                            } else {
                                                try {
                                                    val jsonStr = P2pSessionController.cryptoManager
                                                        .decryptSignalingPayload(env.encryptedSdp, "ICE")
                                                    P2pSessionController.webRtcManager.addRemoteIceCandidate(
                                                        IceCandidatePayload.fromJson(jsonStr)
                                                    )
                                                } catch (e: Exception) {
                                                    Log.w(TAG, "Ignored invalid/stale remote ICE candidate", e)
                                                }
                                            }
                                        }
                                    }

                                    SignalType.HELLO,
                                    SignalType.ANSWER -> Unit
                                }
                            }
                        }
                    }
                }

                if (completed == null && connectionState.value !is WebRtcConnectionState.Connected) {
                    ntfyClient.closeActiveSse()
                    _pinPairingState.update {
                        it.copy(
                            phase = PinPairingPhase.TIMEOUT,
                            errorMessage = "Could not reach Host. Confirm the 4-digit PIN and Topic Secret match on both devices."
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "PIN Join signaling error", e)
                ntfyClient.closeActiveSse()
                _pinPairingState.update {
                    it.copy(
                        phase = PinPairingPhase.ERROR,
                        errorMessage = e.message ?: "Failed to pair with Host"
                    )
                }
            } finally {
                retryHelloJob?.cancel()
            }
        }
    }

    fun resetPinJoinToIdle() {
        cancelActiveSignaling()
        prewarmedJoinPubKey = null
        activeHandshakeStartMs = 0L
        P2pSessionController.endSession(appContext)
        _pinPairingState.value = PinPairingState(phase = PinPairingPhase.IDLE)
    }

    // --- Offline 2-Way QR Mode Fallback ---

    fun startHostQrSession() {
        cancelActiveSignaling()
        prewarmedJoinPubKey = null
        TransferForegroundService.start(appContext)
        _currentScreen.value = AppScreen.HOST_QR
        viewModelScope.launch {
            val result = P2pSessionController.webRtcManager.createSessionOffer()
            result.onFailure { err ->
                showSnackbar(err.message ?: "Failed to create QR session")
            }
        }
    }

    fun openJoinQrScanner() {
        cancelActiveSignaling()
        prewarmedJoinPubKey = null
        _currentScreen.value = AppScreen.JOIN_SCAN_OFFER
    }

    fun openHostAnswerScanner() {
        _currentScreen.value = AppScreen.HOST_SCAN_ANSWER
    }

    fun onOfferCodeCaptured(rawCode: String) {
        TransferForegroundService.start(appContext)
        _currentScreen.value = AppScreen.JOIN_QR
        viewModelScope.launch {
            val result = P2pSessionController.webRtcManager.joinSessionWithOffer(rawCode)
            result.onFailure { err ->
                showSnackbar(err.message ?: "Invalid Offer QR code")
                _currentScreen.value = AppScreen.JOIN_SCAN_OFFER
            }
        }
    }

    fun onAnswerCodeCaptured(rawCode: String) {
        _currentScreen.value = AppScreen.HOST_QR
        viewModelScope.launch {
            val result = P2pSessionController.webRtcManager.applyPeerAnswer(rawCode)
            result.onFailure { err ->
                showSnackbar(err.message ?: "Invalid Answer QR code")
            }
        }
    }

    // --- Navigation & Session Control ---

    fun navigateBack() {
        when (_currentScreen.value) {
            AppScreen.HOST_SCAN_ANSWER -> _currentScreen.value = AppScreen.HOST_QR
            AppScreen.PIN_HOST,
            AppScreen.PIN_JOIN,
            AppScreen.HOST_QR,
            AppScreen.JOIN_SCAN_OFFER,
            AppScreen.JOIN_QR -> {
                cancelActiveSignaling()
                prewarmedJoinPubKey = null
                activeHandshakeStartMs = 0L
                _pinPairingState.value = PinPairingState()
                P2pSessionController.endSession(appContext)
                _currentScreen.value = AppScreen.HOME
            }
            AppScreen.CONNECTED_SHARE -> disconnectSession()
            AppScreen.HOME -> Unit
        }
    }

    fun disconnectSession() {
        cancelActiveSignaling()
        prewarmedJoinPubKey = null
        activeHandshakeStartMs = 0L
        _pinPairingState.value = PinPairingState()
        handleChatDisconnectCleanup()
        P2pSessionController.endSession(appContext)
        _selectedItems.value = emptyMap()
        _showTransfersSheet.value = false
        _currentScreen.value = AppScreen.HOME
        showSnackbar("P2P session disconnected")
    }

    private fun cancelActiveSignaling() {
        signalingJob?.cancel()
        signalingJob = null
        ntfyClient.closeActiveSse()
    }

    override fun onCleared() {
        localTypingStopJob?.cancel()
        peerTypingTimeoutJob?.cancel()
        P2pSessionController.fileTransferManager.onChatMessageReceived = null
        P2pSessionController.fileTransferManager.onChatStateReceived = null
        cancelActiveSignaling()
        ntfyClient.shutdown()
        super.onCleared()
    }

    // --- Media Library & File Transfers ---

    fun refreshAllMedia() {
        viewModelScope.launch {
            _mediaState.update { it.copy(isLoading = true) }
            val imagesDef = async { mediaRepository.loadImages() }
            val videosDef = async { mediaRepository.loadVideos() }
            val apksDef = async { mediaRepository.loadApksAndInstalledApps() }
            val docsDef = async { mediaRepository.loadDocuments() }
            val audioDef = async { mediaRepository.loadAudio() }

            val images = imagesDef.await()
            val videos = videosDef.await()
            val apks = apksDef.await()
            val docs = docsDef.await()
            val audio = audioDef.await()

            _mediaState.update { prev ->
                val existingSafDocs = prev.docs.filter { it.id.startsWith("saf_") }
                val mergedDocs = (existingSafDocs + docs).distinctBy { it.id }
                val existingSafImgs = prev.images.filter { it.id.startsWith("saf_") }
                val mergedImgs = (existingSafImgs + images).distinctBy { it.id }
                val existingSafVids = prev.videos.filter { it.id.startsWith("saf_") }
                val mergedVids = (existingSafVids + videos).distinctBy { it.id }
                val existingSafAudio = prev.audio.filter { it.id.startsWith("saf_") }
                val mergedAudio = (existingSafAudio + audio).distinctBy { it.id }

                MediaLibraryState(
                    images = mergedImgs,
                    videos = mergedVids,
                    apks = apks,
                    docs = mergedDocs,
                    audio = mergedAudio,
                    isLoading = false
                )
            }
        }
    }

    fun onSystemFilesPicked(uris: List<Uri>, fallbackCategory: MediaCategory) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val resolved = mediaRepository.resolvePickedUris(uris, fallbackCategory)
            if (resolved.isEmpty()) return@launch

            _mediaState.update { state ->
                val newImages = (resolved.filter { it.category == MediaCategory.IMAGES } + state.images).distinctBy { it.id }
                val newVideos = (resolved.filter { it.category == MediaCategory.VIDEOS } + state.videos).distinctBy { it.id }
                val newApks = (resolved.filter { it.category == MediaCategory.APKS } + state.apks).distinctBy { it.id }
                val newDocs = (resolved.filter { it.category == MediaCategory.DOCS } + state.docs).distinctBy { it.id }
                val newAudio = (resolved.filter { it.category == MediaCategory.AUDIO } + state.audio).distinctBy { it.id }
                state.copy(
                    images = newImages,
                    videos = newVideos,
                    apks = newApks,
                    docs = newDocs,
                    audio = newAudio
                )
            }

            _selectedItems.update { current ->
                val mutable = current.toMutableMap()
                resolved.forEach { mutable[it.id] = it }
                mutable
            }
            showSnackbar("Added ${resolved.size} file(s) to send queue")
        }
    }

    fun toggleItemSelection(item: ShareableItem) {
        _selectedItems.update { current ->
            val mutable = current.toMutableMap()
            if (mutable.containsKey(item.id)) {
                mutable.remove(item.id)
            } else {
                mutable[item.id] = item
            }
            mutable
        }
    }

    fun clearSelection() {
        _selectedItems.value = emptyMap()
    }

    fun sendSelectedFiles() {
        val items = _selectedItems.value.values.toList()
        if (items.isEmpty()) return
        P2pSessionController.fileTransferManager.enqueueFilesToSend(items)
        _selectedItems.value = emptyMap()
        _showTransfersSheet.value = true
        showSnackbar("Encrypting & sending ${items.size} file(s)...")
    }

    fun setTransfersSheetVisible(visible: Boolean) {
        _showTransfersSheet.value = visible
    }

    fun clearCompletedTransfers() {
        P2pSessionController.fileTransferManager.clearCompletedTransfers()
    }

    fun showSnackbar(message: String) {
        _snackbarMessage.value = message
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }
}
