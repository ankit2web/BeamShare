package com.example.ui

import android.app.Application
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.MediaRepository
import com.example.data.SettingsRepository
import com.example.data.SignalingSettings
import com.example.service.P2pSessionController
import com.example.service.TransferForegroundService
import com.example.signaling.NtfySignalingClient
import com.example.signaling.SignalType
import com.example.signaling.SignalingEnvelope
import com.example.signaling.SseEvent
import com.example.transfer.MediaCategory
import com.example.transfer.ShareableItem
import com.example.transfer.TransferItem
import com.example.webrtc.WebRtcConnectionState
import kotlinx.coroutines.CancellationException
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
    EXCHANGING_KEYS,
    ESTABLISHING_TUNNEL,
    TIMEOUT,
    ERROR
}

data class PinPairingState(
    val pin: String = "",
    val phase: PinPairingPhase = PinPairingPhase.IDLE,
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
        private const val JOIN_PAIRING_TIMEOUT_MS = 60_000L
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

    private var signalingJob: Job? = null

    init {
        P2pSessionController.init(appContext)
        connectionState = P2pSessionController.webRtcManager.connectionState
        transfers = P2pSessionController.fileTransferManager.transfers
        observeConnectionForAutoNavigation()
    }

    private fun observeConnectionForAutoNavigation() {
        viewModelScope.launch {
            connectionState.collect { state ->
                if (state is WebRtcConnectionState.Connected) {
                    // Close OkHttp SSE signaling immediately so all file transfers run 100% P2P
                    cancelActiveSignaling()
                    _pinPairingState.value = PinPairingState()
                    if (_currentScreen.value != AppScreen.CONNECTED_SHARE) {
                        _currentScreen.value = AppScreen.CONNECTED_SHARE
                        refreshAllMedia()
                    }
                }
            }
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

    // --- 4-Digit PIN Pairing via Configurable ntfy.sh Signaling ---

    fun startPinHostSession() {
        cancelActiveSignaling()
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
                                            activeNonce = env.nonce
                                            _pinPairingState.update { it.copy(phase = PinPairingPhase.EXCHANGING_KEYS) }

                                            P2pSessionController.cryptoManager.deriveSharedKeyWithPinSecret(
                                                remotePublicKeyBase64 = env.pubKey,
                                                topicSecret = currentSettings.topicSecret,
                                                pin = pin,
                                                sessionNonceBase64 = env.nonce
                                            )
                                            val fp = P2pSessionController.cryptoManager.safetyFingerprint
                                            _pinPairingState.update {
                                                it.copy(
                                                    phase = PinPairingPhase.ESTABLISHING_TUNNEL,
                                                    safetyFingerprint = fp
                                                )
                                            }

                                            val offerSdp = P2pSessionController.webRtcManager
                                                .createRawOfferForSignaling()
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
        _pinPairingState.value = PinPairingState(phase = PinPairingPhase.IDLE)
        _currentScreen.value = AppScreen.PIN_JOIN
    }

    fun connectWithPin(rawPin: String) {
        val cleanPin = rawPin.filter { it.isDigit() }.take(4)
        if (cleanPin.length != 4) {
            showSnackbar("Enter a 4-digit PIN")
            return
        }

        cancelActiveSignaling()
        P2pSessionController.webRtcManager.disconnect()
        TransferForegroundService.start(appContext)

        val currentSettings = settings.value
        val topic = NtfySignalingClient.deriveTopic(currentSettings.topicSecret, cleanPin)
        val localSenderId = UUID.randomUUID().toString()
        val (localPubKey, _) = P2pSessionController.cryptoManager.initializeSession(generateSalt = false)
        val nonceBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
        val sessionNonce = Base64.encodeToString(nonceBytes, Base64.NO_WRAP)

        _pinPairingState.value = PinPairingState(
            pin = cleanPin,
            phase = PinPairingPhase.WAITING_FOR_PEER
        )

        signalingJob = viewModelScope.launch {
            var retryHelloJob: Job? = null
            try {
                val completed = withTimeoutOrNull(JOIN_PAIRING_TIMEOUT_MS) {
                    var handledOffer = false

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

                                // Gently re-send HELLO once if Host opened the screen a few seconds later
                                retryHelloJob?.cancel()
                                retryHelloJob = launch {
                                    delay(4_500L)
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
                                if (env.type == SignalType.OFFER &&
                                    !handledOffer &&
                                    env.nonce == sessionNonce &&
                                    !env.encryptedSdp.isNullOrBlank()
                                ) {
                                    handledOffer = true
                                    retryHelloJob?.cancel()
                                    _pinPairingState.update { it.copy(phase = PinPairingPhase.EXCHANGING_KEYS) }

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
                                            phase = PinPairingPhase.ESTABLISHING_TUNNEL,
                                            safetyFingerprint = fp
                                        )
                                    }

                                    val answerSdp = P2pSessionController.webRtcManager
                                        .createRawAnswerForSignaling(offerSdp)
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
        P2pSessionController.endSession(appContext)
        _pinPairingState.value = PinPairingState(phase = PinPairingPhase.IDLE)
    }

    // --- Offline 2-Way QR Mode Fallback ---

    fun startHostQrSession() {
        cancelActiveSignaling()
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
        _pinPairingState.value = PinPairingState()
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
