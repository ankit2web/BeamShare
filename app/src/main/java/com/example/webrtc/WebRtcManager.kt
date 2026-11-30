package com.example.webrtc

import android.content.Context
import android.util.Log
import com.example.crypto.E2eeCryptoManager
import com.example.signaling.IceCandidatePayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

enum class PeerRole {
    NONE,
    HOST,
    JOINER
}

sealed class WebRtcConnectionState {
    data object Idle : WebRtcConnectionState()
    data object GatheringOffer : WebRtcConnectionState()
    data class WaitingForAnswer(
        val compressedOffer: String,
        val iceCandidateCount: Int
    ) : WebRtcConnectionState()
    data object GatheringAnswer : WebRtcConnectionState()
    data class WaitingForHostScan(
        val compressedAnswer: String,
        val iceCandidateCount: Int,
        val safetyFingerprint: String
    ) : WebRtcConnectionState()
    data class Connecting(val safetyFingerprint: String) : WebRtcConnectionState()
    data class Connected(
        val role: PeerRole,
        val safetyFingerprint: String
    ) : WebRtcConnectionState()
    data class Error(val message: String) : WebRtcConnectionState()
}

/**
 * Thread-safe queue for remote Trickle ICE candidates that may arrive over signaling before
 * `setRemoteDescription()` completes. Extracted as an internal helper for deterministic unit testing.
 */
internal class RemoteIceCandidateQueue {
    private val lock = Any()
    private val pending = ArrayList<IceCandidatePayload>()
    private var remoteDescriptionReady = false

    fun enqueueOrDispatch(
        candidate: IceCandidatePayload,
        dispatch: (IceCandidatePayload) -> Unit
    ): Boolean {
        synchronized(lock) {
            return if (remoteDescriptionReady) {
                dispatch(candidate)
                true
            } else {
                pending.add(candidate)
                false
            }
        }
    }

    fun markRemoteDescriptionReadyAndFlush(dispatch: (IceCandidatePayload) -> Unit): Int {
        val toFlush: List<IceCandidatePayload>
        synchronized(lock) {
            remoteDescriptionReady = true
            if (pending.isEmpty()) return 0
            toFlush = pending.toList()
            pending.clear()
        }
        toFlush.forEach(dispatch)
        return toFlush.size
    }

    fun pendingCount(): Int = synchronized(lock) { pending.size }

    fun reset() {
        synchronized(lock) {
            remoteDescriptionReady = false
            pending.clear()
        }
    }
}

/**
 * Zero-backend WebRTC manager supporting both:
 * 1. Sub-second Trickle ICE over encrypted ntfy.sh signaling (4-digit PIN mode) with startup
 *    PeerConnectionFactory pre-warming, `iceCandidatePoolSize = 2`, and early Joiner pre-warming.
 * 2. Offline 2-way QR handshake mode (waits for IceGatheringState.COMPLETE so all candidates are
 *    embedded in a single compact BD2 QR code).
 */
class WebRtcManager(
    private val context: Context,
    private val cryptoManager: E2eeCryptoManager
) : DataChannelTransport {

    companion object {
        private const val TAG = "WebRtcManager"
        private const val DATA_CHANNEL_LABEL = "beamdrop-e2ee-files"
        private const val ICE_GATHERING_TIMEOUT_MS = 10_000L
        internal const val ICE_CANDIDATE_POOL_SIZE = 2

        internal val STUN_SERVERS = listOf(
            "stun:stun.cloudflare.com:3478",
            "stun:stun.l.google.com:19302"
        )

        private val factoryInitialized = AtomicBoolean(false)
        private val factoryLock = Any()

        @Volatile
        private var sharedPeerConnectionFactory: PeerConnectionFactory? = null
    }

    private val prewarmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _connectionState = MutableStateFlow<WebRtcConnectionState>(WebRtcConnectionState.Idle)
    val connectionState: StateFlow<WebRtcConnectionState> = _connectionState.asStateFlow()

    private val _bufferedAmountFlow = MutableStateFlow(0L)
    override val bufferedAmountFlow: StateFlow<Long> = _bufferedAmountFlow.asStateFlow()

    private val pcLock = Any()
    private val dcLock = Any()
    private val remoteIceQueue = RemoteIceCandidateQueue()

    @Volatile
    private var peerConnection: PeerConnection? = null

    @Volatile
    private var prewarmedJoinPeerConnection: PeerConnection? = null

    @Volatile
    private var dataChannel: DataChannel? = null

    @Volatile
    private var currentRole: PeerRole = PeerRole.NONE

    @Volatile
    private var gatheredCandidateCount: Int = 0

    @Volatile
    private var trickleIceActive: Boolean = false

    @Volatile
    private var localIceCandidateCallback: ((IceCandidatePayload) -> Unit)? = null

    private var iceGatheringCompleteDeferred: CompletableDeferred<Unit>? = null

    override var onBinaryFrameReceived: ((ByteArray) -> Unit)? = null
    override var onChannelClosed: (() -> Unit)? = null

    /**
     * Pre-initializes the native WebRTC [PeerConnectionFactory] once on a background thread at app
     * startup so the first pairing attempt pays zero factory/JNI initialization overhead.
     */
    fun prewarmFactoryAsync() {
        if (sharedPeerConnectionFactory != null) return
        prewarmScope.launch {
            try {
                ensureFactory()
                Log.d(TAG, "WebRTC PeerConnectionFactory pre-warmed at startup")
            } catch (t: Throwable) {
                // Safe no-op in JVM/Robolectric test environments without native WebRTC .so
                Log.w(TAG, "PeerConnectionFactory pre-warm skipped: ${t.message}")
            }
        }
    }

    /**
     * Pre-creates a Joiner [PeerConnection] with `iceCandidatePoolSize = 2` as soon as the user
     * types the 3rd digit of the 4-digit PIN, so STUN sockets & candidate slots are already warm
     * before the 4th digit triggers pairing.
     */
    fun prewarmJoinPeerConnectionAsync() {
        prewarmScope.launch {
            try {
                synchronized(pcLock) {
                    if (prewarmedJoinPeerConnection != null || peerConnection != null) return@launch
                }
                val pc = createPeerConnection()
                synchronized(pcLock) {
                    if (prewarmedJoinPeerConnection == null && peerConnection == null) {
                        prewarmedJoinPeerConnection = pc
                        Log.d(TAG, "Pre-warmed Joiner PeerConnection (poolSize=$ICE_CANDIDATE_POOL_SIZE)")
                    } else {
                        try {
                            pc.close()
                            pc.dispose()
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Joiner PeerConnection pre-warm skipped: ${t.message}")
            }
        }
    }

    private fun ensureFactory(): PeerConnectionFactory {
        sharedPeerConnectionFactory?.let { return it }
        synchronized(factoryLock) {
            sharedPeerConnectionFactory?.let { return it }
            if (factoryInitialized.compareAndSet(false, true)) {
                val initOptions = PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
                PeerConnectionFactory.initialize(initOptions)
            }
            return PeerConnectionFactory.builder()
                .createPeerConnectionFactory()
                .also { sharedPeerConnectionFactory = it }
        }
    }

    // --- Offline 2-Way QR Mode (Full ICE Gathering) ---

    /**
     * Device A (Host, Offline QR): Creates PeerConnection, opens bidirectional RTCDataChannel,
     * waits until IceGatheringState.COMPLETE, and compresses Offer + ECDH public key + salt.
     */
    suspend fun createSessionOffer(): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            resetInternal()
            currentRole = PeerRole.HOST
            trickleIceActive = false
            _connectionState.value = WebRtcConnectionState.GatheringOffer

            val (localPubKey, localSalt) = cryptoManager.initializeSession(generateSalt = true)
            iceGatheringCompleteDeferred = CompletableDeferred()
            gatheredCandidateCount = 0

            val pc = createPeerConnection()
            synchronized(pcLock) { peerConnection = pc }

            val dcInit = DataChannel.Init().apply {
                ordered = true
                negotiated = false
            }
            val channel = pc.createDataChannel(DATA_CHANNEL_LABEL, dcInit)
                ?: throw IllegalStateException("Failed to create RTCDataChannel")
            attachDataChannel(channel)

            val offer = createOfferSuspend(pc)
            setLocalDescriptionSuspend(pc, offer)

            // Offline QR requires all ICE candidates embedded in the single Offer QR code
            withTimeoutOrNull(ICE_GATHERING_TIMEOUT_MS) {
                iceGatheringCompleteDeferred?.await()
            }

            val finalLocalSdp = pc.localDescription?.description
                ?: throw IllegalStateException("Local SDP description is null after ICE gathering")

            val compressed = SdpCompressor.compress(
                SdpHandshakePayload(
                    type = "offer",
                    sdp = finalLocalSdp,
                    publicKey = localPubKey,
                    salt = localSalt
                )
            )
            _connectionState.value = WebRtcConnectionState.WaitingForAnswer(
                compressedOffer = compressed,
                iceCandidateCount = gatheredCandidateCount
            )
            compressed
        }.onFailure { err ->
            Log.e(TAG, "createSessionOffer failed", err)
            _connectionState.value = WebRtcConnectionState.Error(err.message ?: "Failed to create session")
        }
    }

    /**
     * Device B (Joiner, Offline QR): Parses QR #1 Offer, derives AES-256-GCM key, sets remote Offer,
     * creates Answer, waits for IceGatheringState.COMPLETE, and returns compressed QR #2 Answer.
     */
    suspend fun joinSessionWithOffer(compressedOffer: String): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            val offerPayload = SdpCompressor.decompress(compressedOffer)
            require(offerPayload.type == "offer") { "Expected an Offer QR code (#1), got ${offerPayload.type}" }

            resetInternal()
            currentRole = PeerRole.JOINER
            trickleIceActive = false
            _connectionState.value = WebRtcConnectionState.GatheringAnswer

            val (localPubKey, _) = cryptoManager.initializeSession(generateSalt = false)
            cryptoManager.deriveSharedKey(
                remotePublicKeyBase64 = offerPayload.publicKey,
                remoteSaltBase64 = offerPayload.salt
            )

            iceGatheringCompleteDeferred = CompletableDeferred()
            gatheredCandidateCount = 0

            val pc = createPeerConnection()
            synchronized(pcLock) { peerConnection = pc }

            val remoteSdp = SessionDescription(SessionDescription.Type.OFFER, offerPayload.sdp)
            setRemoteDescriptionSuspend(pc, remoteSdp)

            val answer = createAnswerSuspend(pc)
            setLocalDescriptionSuspend(pc, answer)

            withTimeoutOrNull(ICE_GATHERING_TIMEOUT_MS) {
                iceGatheringCompleteDeferred?.await()
            }

            val finalAnswerSdp = pc.localDescription?.description
                ?: throw IllegalStateException("Local Answer SDP is null after ICE gathering")

            val compressedAnswer = SdpCompressor.compress(
                SdpHandshakePayload(
                    type = "answer",
                    sdp = finalAnswerSdp,
                    publicKey = localPubKey,
                    salt = null
                )
            )
            _connectionState.value = WebRtcConnectionState.WaitingForHostScan(
                compressedAnswer = compressedAnswer,
                iceCandidateCount = gatheredCandidateCount,
                safetyFingerprint = cryptoManager.safetyFingerprint
            )
            compressedAnswer
        }.onFailure { err ->
            Log.e(TAG, "joinSessionWithOffer failed", err)
            _connectionState.value = WebRtcConnectionState.Error(err.message ?: "Invalid Offer QR code")
        }
    }

    /**
     * Device A (Host, Offline QR): Applies Device B's QR #2 Answer, completes ECDH key agreement,
     * and opens the bidirectional encrypted tunnel.
     */
    suspend fun applyPeerAnswer(compressedAnswer: String): Result<Unit> = withContext(Dispatchers.Default) {
        runCatching {
            val answerPayload = SdpCompressor.decompress(compressedAnswer)
            require(answerPayload.type == "answer") { "Expected an Answer QR code (#2), got ${answerPayload.type}" }

            val pc = synchronized(pcLock) { peerConnection }
                ?: throw IllegalStateException("No active Host session. Create a session first.")

            cryptoManager.deriveSharedKey(
                remotePublicKeyBase64 = answerPayload.publicKey,
                remoteSaltBase64 = null
            )

            _connectionState.value = WebRtcConnectionState.Connecting(cryptoManager.safetyFingerprint)

            val remoteAnswer = SessionDescription(SessionDescription.Type.ANSWER, answerPayload.sdp)
            setRemoteDescriptionSuspend(pc, remoteAnswer)

            if (isDataChannelOpen()) {
                _connectionState.value = WebRtcConnectionState.Connected(
                    role = currentRole,
                    safetyFingerprint = cryptoManager.safetyFingerprint
                )
            }
        }.onFailure { err ->
            Log.e(TAG, "applyPeerAnswer failed", err)
            _connectionState.value = WebRtcConnectionState.Error(err.message ?: "Failed to apply Answer code")
        }
    }

    // --- Fast Sub-Second Trickle ICE PIN Signaling Mode ---

    /**
     * Trickle ICE Host: Creates PeerConnection & DataChannel without waiting for
     * `IceGatheringState.COMPLETE`. Returns the Offer SDP immediately after `setLocalDescription()`
     * while streaming each discovered local ICE candidate via [onIceCandidate].
     */
    suspend fun createRawOfferForSignaling(
        onIceCandidate: (IceCandidatePayload) -> Unit
    ): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            resetInternal(clearCrypto = false, preservePrewarmedJoinPc = false)
            currentRole = PeerRole.HOST
            trickleIceActive = true
            localIceCandidateCallback = onIceCandidate
            _connectionState.value = WebRtcConnectionState.Connecting(cryptoManager.safetyFingerprint)
            gatheredCandidateCount = 0

            val pc = createPeerConnection()
            synchronized(pcLock) { peerConnection = pc }

            val dcInit = DataChannel.Init().apply {
                ordered = true
                negotiated = false
            }
            val channel = pc.createDataChannel(DATA_CHANNEL_LABEL, dcInit)
                ?: throw IllegalStateException("Failed to create RTCDataChannel")
            attachDataChannel(channel)

            val offer = createOfferSuspend(pc)
            setLocalDescriptionSuspend(pc, offer)

            // Return immediately for Trickle ICE — do NOT block waiting for IceGatheringState.COMPLETE
            pc.localDescription?.description ?: offer.description
        }.onFailure { err ->
            Log.e(TAG, "createRawOfferForSignaling failed", err)
            _connectionState.value = WebRtcConnectionState.Error(err.message ?: "Failed to create WebRTC Offer")
        }
    }

    /**
     * Trickle ICE Joiner: Adopts the pre-warmed Joiner PeerConnection (if prepared at 3rd PIN digit),
     * sets remote Offer SDP, flushes any early remote ICE candidates, sets local Answer SDP, and
     * immediately returns the Answer SDP without waiting for `IceGatheringState.COMPLETE`.
     */
    suspend fun createRawAnswerForSignaling(
        remoteOfferSdp: String,
        onIceCandidate: (IceCandidatePayload) -> Unit
    ): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            resetInternal(clearCrypto = false, preservePrewarmedJoinPc = true)
            currentRole = PeerRole.JOINER
            trickleIceActive = true
            localIceCandidateCallback = onIceCandidate
            _connectionState.value = WebRtcConnectionState.Connecting(cryptoManager.safetyFingerprint)
            gatheredCandidateCount = 0

            val pc = synchronized(pcLock) {
                val adopted = prewarmedJoinPeerConnection
                prewarmedJoinPeerConnection = null
                val chosen = adopted ?: createPeerConnection()
                peerConnection = chosen
                chosen
            }

            val remoteSdp = SessionDescription(SessionDescription.Type.OFFER, remoteOfferSdp)
            setRemoteDescriptionSuspend(pc, remoteSdp)
            flushPendingRemoteIceCandidates(pc)

            val answer = createAnswerSuspend(pc)
            setLocalDescriptionSuspend(pc, answer)

            // Return immediately for Trickle ICE — do NOT block waiting for IceGatheringState.COMPLETE
            pc.localDescription?.description ?: answer.description
        }.onFailure { err ->
            Log.e(TAG, "createRawAnswerForSignaling failed", err)
            _connectionState.value = WebRtcConnectionState.Error(err.message ?: "Failed to create WebRTC Answer")
        }
    }

    /**
     * Trickle ICE Host: Applies decrypted Answer SDP from Joiner and immediately flushes any
     * remote ICE candidates that arrived prior to the Answer.
     */
    suspend fun applyRawAnswerForSignaling(remoteAnswerSdp: String): Result<Unit> = withContext(Dispatchers.Default) {
        runCatching {
            val pc = synchronized(pcLock) { peerConnection }
                ?: throw IllegalStateException("No active Host PeerConnection")
            val remoteAnswer = SessionDescription(SessionDescription.Type.ANSWER, remoteAnswerSdp)
            setRemoteDescriptionSuspend(pc, remoteAnswer)
            flushPendingRemoteIceCandidates(pc)

            if (isDataChannelOpen()) {
                _connectionState.value = WebRtcConnectionState.Connected(
                    role = currentRole,
                    safetyFingerprint = cryptoManager.safetyFingerprint
                )
            }
        }.onFailure { err ->
            Log.e(TAG, "applyRawAnswerForSignaling failed", err)
            _connectionState.value = WebRtcConnectionState.Error(err.message ?: "Failed to apply WebRTC Answer")
        }
    }

    /**
     * Adds an incoming Trickle ICE candidate from the remote peer, automatically queuing it if
     * `setRemoteDescription()` has not completed yet.
     */
    fun addRemoteIceCandidate(candidate: IceCandidatePayload) {
        remoteIceQueue.enqueueOrDispatch(candidate) { item ->
            applyIceCandidateToPeerConnection(item)
        }
    }

    private fun flushPendingRemoteIceCandidates(pc: PeerConnection) {
        val flushed = remoteIceQueue.markRemoteDescriptionReadyAndFlush { item ->
            try {
                pc.addIceCandidate(IceCandidate(item.sdpMid, item.sdpMLineIndex, item.sdp))
            } catch (e: Exception) {
                Log.w(TAG, "Failed adding queued remote ICE candidate", e)
            }
        }
        if (flushed > 0) {
            Log.d(TAG, "Flushed $flushed queued remote Trickle ICE candidates")
        }
    }

    private fun applyIceCandidateToPeerConnection(item: IceCandidatePayload) {
        synchronized(pcLock) {
            val pc = peerConnection ?: return
            try {
                pc.addIceCandidate(IceCandidate(item.sdpMid, item.sdpMLineIndex, item.sdp))
            } catch (e: Exception) {
                Log.w(TAG, "Failed adding remote ICE candidate", e)
            }
        }
    }

    // --- DataChannelTransport Implementation ---

    override fun sendBinaryFrame(bytes: ByteArray): Boolean {
        synchronized(dcLock) {
            val dc = dataChannel ?: return false
            return try {
                if (dc.state() != DataChannel.State.OPEN) return false
                val buffer = DataChannel.Buffer(ByteBuffer.wrap(bytes), true)
                val ok = dc.send(buffer)
                _bufferedAmountFlow.value = dc.bufferedAmount()
                ok
            } catch (e: Exception) {
                Log.w(TAG, "sendBinaryFrame failed", e)
                false
            }
        }
    }

    override fun currentBufferedAmount(): Long = synchronized(dcLock) {
        try {
            dataChannel?.bufferedAmount() ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    override fun isDataChannelOpen(): Boolean = synchronized(dcLock) {
        try {
            dataChannel?.state() == DataChannel.State.OPEN
        } catch (_: Exception) {
            false
        }
    }

    fun disconnect(preservePrewarmedJoinPc: Boolean = false) {
        resetInternal(clearCrypto = true, preservePrewarmedJoinPc = preservePrewarmedJoinPc)
        _connectionState.value = WebRtcConnectionState.Idle
    }

    private fun resetInternal(
        clearCrypto: Boolean = true,
        preservePrewarmedJoinPc: Boolean = false
    ) {
        iceGatheringCompleteDeferred?.cancel()
        iceGatheringCompleteDeferred = null
        trickleIceActive = false
        localIceCandidateCallback = null
        remoteIceQueue.reset()

        synchronized(dcLock) {
            val oldDc = dataChannel
            dataChannel = null
            try {
                oldDc?.unregisterObserver()
                oldDc?.close()
                oldDc?.dispose()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing DataChannel", e)
            }
        }

        val oldPc: PeerConnection?
        val oldPrewarmed: PeerConnection?
        synchronized(pcLock) {
            oldPc = peerConnection
            peerConnection = null
            if (!preservePrewarmedJoinPc) {
                oldPrewarmed = prewarmedJoinPeerConnection
                prewarmedJoinPeerConnection = null
            } else {
                oldPrewarmed = null
            }
        }
        try {
            oldPc?.close()
            oldPc?.dispose()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing PeerConnection", e)
        }
        try {
            oldPrewarmed?.close()
            oldPrewarmed?.dispose()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing pre-warmed PeerConnection", e)
        }

        if (clearCrypto) {
            cryptoManager.clear()
        }
        currentRole = PeerRole.NONE
        gatheredCandidateCount = 0
        _bufferedAmountFlow.value = 0L
    }

    private fun createPeerConnection(): PeerConnection {
        val factory = ensureFactory()
        val iceServers = STUN_SERVERS.map { uri ->
            PeerConnection.IceServer.builder(uri).createIceServer()
        }
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            iceCandidatePoolSize = ICE_CANDIDATE_POOL_SIZE
        }

        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState?) {
                Log.d(TAG, "SignalingState: $newState")
            }

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                Log.d(TAG, "IceConnectionState: $newState")
                when (newState) {
                    PeerConnection.IceConnectionState.CHECKING -> {
                        if (cryptoManager.isReady() && _connectionState.value !is WebRtcConnectionState.Connected) {
                            _connectionState.value = WebRtcConnectionState.Connecting(cryptoManager.safetyFingerprint)
                        }
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        // Transient in WebRTC (often occurs briefly under heavy link saturation);
                        // wait for ICE recovery or terminal FAILED/CLOSED/DataChannel CLOSED.
                        Log.w(TAG, "ICE temporarily disconnected; awaiting recovery")
                    }
                    PeerConnection.IceConnectionState.FAILED,
                    PeerConnection.IceConnectionState.CLOSED -> {
                        _bufferedAmountFlow.value = 0L
                        if (_connectionState.value is WebRtcConnectionState.Connected) {
                            _connectionState.value = WebRtcConnectionState.Error("Peer connection dropped ($newState)")
                            onChannelClosed?.invoke()
                        }
                    }
                    else -> Unit
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
                Log.d(TAG, "IceGatheringState: $newState")
                if (newState == PeerConnection.IceGatheringState.COMPLETE) {
                    iceGatheringCompleteDeferred?.complete(Unit)
                }
            }

            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate != null) {
                    gatheredCandidateCount++
                    if (trickleIceActive && _connectionState.value !is WebRtcConnectionState.Connected) {
                        val payload = IceCandidatePayload(
                            sdpMid = candidate.sdpMid ?: "0",
                            sdpMLineIndex = candidate.sdpMLineIndex,
                            sdp = candidate.sdp
                        )
                        localIceCandidateCallback?.invoke(payload)
                    }
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) = Unit

            override fun onDataChannel(remoteChannel: DataChannel?) {
                Log.d(TAG, "Remote DataChannel received: ${remoteChannel?.label()}")
                if (remoteChannel != null) {
                    attachDataChannel(remoteChannel)
                }
            }
        }

        return factory.createPeerConnection(rtcConfig, observer)
            ?: throw IllegalStateException("Failed to initialize WebRTC PeerConnection")
    }

    private fun attachDataChannel(channel: DataChannel) {
        synchronized(dcLock) {
            dataChannel = channel
            channel.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) {
                    val amount = synchronized(dcLock) {
                        try {
                            if (dataChannel === channel) channel.bufferedAmount() else return
                        } catch (_: Exception) {
                            return
                        }
                    }
                    _bufferedAmountFlow.value = amount
                }

                override fun onStateChange() {
                    val state = synchronized(dcLock) {
                        try {
                            if (dataChannel === channel) channel.state() else return
                        } catch (_: Exception) {
                            return
                        }
                    }
                    Log.d(TAG, "DataChannel state -> $state")
                    when (state) {
                        DataChannel.State.OPEN -> {
                            trickleIceActive = false
                            localIceCandidateCallback = null
                            _bufferedAmountFlow.value = currentBufferedAmount()
                            _connectionState.value = WebRtcConnectionState.Connected(
                                role = currentRole,
                                safetyFingerprint = cryptoManager.safetyFingerprint
                            )
                        }
                        DataChannel.State.CLOSING,
                        DataChannel.State.CLOSED -> {
                            _bufferedAmountFlow.value = 0L
                            if (_connectionState.value is WebRtcConnectionState.Connected) {
                                _connectionState.value = WebRtcConnectionState.Error("Peer disconnected")
                                onChannelClosed?.invoke()
                            }
                        }
                        else -> Unit
                    }
                }

                override fun onMessage(buffer: DataChannel.Buffer) {
                    try {
                        val byteBuffer = buffer.data
                        val bytes = ByteArray(byteBuffer.remaining())
                        byteBuffer.get(bytes)
                        onBinaryFrameReceived?.invoke(bytes)
                    } catch (e: Exception) {
                        Log.w(TAG, "Error reading DataChannel message", e)
                    }
                }
            })
        }
    }

    private suspend fun createOfferSuspend(pc: PeerConnection): SessionDescription {
        val deferred = CompletableDeferred<SessionDescription>()
        pc.createOffer(object : SimpleSdpObserver(
            onSuccessCreate = { deferred.complete(it) },
            onFailure = { deferred.completeExceptionally(IllegalStateException(it)) }
        ) {}, MediaConstraints())
        return deferred.await()
    }

    private suspend fun createAnswerSuspend(pc: PeerConnection): SessionDescription {
        val deferred = CompletableDeferred<SessionDescription>()
        pc.createAnswer(object : SimpleSdpObserver(
            onSuccessCreate = { deferred.complete(it) },
            onFailure = { deferred.completeExceptionally(IllegalStateException(it)) }
        ) {}, MediaConstraints())
        return deferred.await()
    }

    private suspend fun setLocalDescriptionSuspend(pc: PeerConnection, sdp: SessionDescription) {
        val deferred = CompletableDeferred<Unit>()
        pc.setLocalDescription(object : SimpleSdpObserver(
            onSuccessSet = { deferred.complete(Unit) },
            onFailure = { deferred.completeExceptionally(IllegalStateException(it)) }
        ) {}, sdp)
        deferred.await()
    }

    private suspend fun setRemoteDescriptionSuspend(pc: PeerConnection, sdp: SessionDescription) {
        val deferred = CompletableDeferred<Unit>()
        pc.setRemoteDescription(object : SimpleSdpObserver(
            onSuccessSet = { deferred.complete(Unit) },
            onFailure = { deferred.completeExceptionally(IllegalStateException(it)) }
        ) {}, sdp)
        deferred.await()
    }

    private open class SimpleSdpObserver(
        private val onSuccessCreate: (SessionDescription) -> Unit = {},
        private val onSuccessSet: () -> Unit = {},
        private val onFailure: (String) -> Unit = {}
    ) : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {
            if (sdp != null) onSuccessCreate(sdp) else onFailure("SDP was null")
        }

        override fun onSetSuccess() = onSuccessSet()
        override fun onCreateFailure(error: String?) = onFailure(error ?: "SDP create failed")
        override fun onSetFailure(error: String?) = onFailure(error ?: "SDP set failed")
    }
}
