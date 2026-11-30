package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import com.example.crypto.E2eeCryptoManager
import com.example.data.SignalingSettings
import com.example.signaling.IceCandidatePayload
import com.example.signaling.NtfySignalingClient
import com.example.signaling.SignalType
import com.example.signaling.SignalingEnvelope
import com.example.ui.PinPairingPhase
import com.example.ui.PinPairingState
import com.example.ui.screens.PinJoinScreen
import com.example.ui.theme.BeamDropTheme
import com.example.webrtc.RemoteIceCandidateQueue
import com.example.webrtc.WebRtcManager
import okhttp3.Protocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrickleIceSignalingTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sharedHttpClientUsesHttp2AndIsSingleton() {
        val c1 = NtfySignalingClient.sharedHttpClient
        val c2 = NtfySignalingClient.sharedHttpClient
        assertSame(c1, c2)
        assertEquals(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1), c1.protocols)
    }

    @Test
    fun stunServersAndIceCandidatePoolSizeMatchSpec() {
        assertEquals(
            listOf("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"),
            WebRtcManager.STUN_SERVERS
        )
        assertEquals(2, WebRtcManager.ICE_CANDIDATE_POOL_SIZE)
    }

    @Test
    fun trickleIceCandidateEncryptsAndParsesOverNtfySse() {
        val hostCrypto = E2eeCryptoManager()
        val joinerCrypto = E2eeCryptoManager()
        val (hostPub, _) = hostCrypto.initializeSession(generateSalt = false)
        val (joinerPub, _) = joinerCrypto.initializeSession(generateSalt = false)
        val nonce = "dHJpY2tsZU5vbmNlMTIzNA=="

        hostCrypto.deriveSharedKeyWithPinSecret(joinerPub, "beamdrop-public", "4829", nonce)
        joinerCrypto.deriveSharedKeyWithPinSecret(hostPub, "beamdrop-public", "4829", nonce)

        val candidate = IceCandidatePayload(
            sdpMid = "0",
            sdpMLineIndex = 0,
            sdp = "candidate:1 1 udp 2113937151 192.168.1.42 51234 typ host"
        )
        val encryptedIce = hostCrypto.encryptSignalingPayload(candidate.toJson(), "ICE")
        val envelope = SignalingEnvelope(
            type = SignalType.ICE,
            senderId = "host-1",
            nonce = nonce,
            encryptedSdp = encryptedIce
        )
        val encodedEnvelope = NtfySignalingClient.encodeEnvelopeJson(envelope)

        // Wrap in ntfy SSE data event JSON
        val ntfyData = JSONObject().apply {
            put("id", "msg_ice_1")
            put("event", "message")
            put("message", encodedEnvelope)
        }.toString()

        // Host ignores its own echo
        val selfParsed = NtfySignalingClient.parseNtfySseData(ntfyData, "host-1", mutableSetOf())
        assertNull(selfParsed)

        // Joiner parses lightweight ICE envelope (without pubKey) and decrypts candidate
        val seen = mutableSetOf<String>()
        val peerParsed = NtfySignalingClient.parseNtfySseData(ntfyData, "joiner-2", seen)
        assertNotNull(peerParsed)
        assertEquals(SignalType.ICE, peerParsed!!.type)
        assertEquals(nonce, peerParsed.nonce)

        val decryptedJson = joinerCrypto.decryptSignalingPayload(peerParsed.encryptedSdp!!, "ICE")
        val restored = IceCandidatePayload.fromJson(decryptedJson)
        assertEquals(candidate, restored)

        // Duplicate ntfy message ID is deduplicated
        assertNull(NtfySignalingClient.parseNtfySseData(ntfyData, "joiner-2", seen))
    }

    @Test
    fun remoteIceCandidateQueueBuffersUntilRemoteDescriptionReadyThenFlushesInOrder() {
        val queue = RemoteIceCandidateQueue()
        val dispatched = mutableListOf<IceCandidatePayload>()

        val c1 = IceCandidatePayload("0", 0, "candidate:1")
        val c2 = IceCandidatePayload("0", 0, "candidate:2")
        val c3 = IceCandidatePayload("0", 0, "candidate:3")

        // Before remoteDescription is set, candidates must buffer instead of dispatching
        assertFalse(queue.enqueueOrDispatch(c1) { dispatched.add(it) })
        assertFalse(queue.enqueueOrDispatch(c2) { dispatched.add(it) })
        assertEquals(2, queue.pendingCount())
        assertTrue(dispatched.isEmpty())

        // Once setRemoteDescription succeeds, queued candidates flush in exact FIFO order
        val flushedCount = queue.markRemoteDescriptionReadyAndFlush { dispatched.add(it) }
        assertEquals(2, flushedCount)
        assertEquals(0, queue.pendingCount())
        assertEquals(listOf(c1, c2), dispatched)

        // Subsequent candidates dispatch immediately without buffering
        assertTrue(queue.enqueueOrDispatch(c3) { dispatched.add(it) })
        assertEquals(listOf(c1, c2, c3), dispatched)
    }

    @Test
    fun pinJoinScreenPrewarmsOnThirdDigitAndShowsSubSecondStatuses() {
        var prewarmCalls = 0
        var connectedPin: String? = null
        var state by mutableStateOf(PinPairingState(phase = PinPairingPhase.IDLE))

        composeRule.setContent {
            BeamDropTheme {
                PinJoinScreen(
                    pairingState = state,
                    settings = SignalingSettings(),
                    onPrewarmJoin = { prewarmCalls++ },
                    onConnectPin = { connectedPin = it },
                    onRetryReset = {},
                    onBack = {}
                )
            }
        }

        // Typing first 2 digits does not pre-warm yet
        composeRule.onNodeWithTag("join_pin_input").performTextInput("48")
        composeRule.waitForIdle()
        assertEquals(0, prewarmCalls)
        assertNull(connectedPin)

        // Typing 3rd digit immediately pre-warms PeerConnection + ECDH keypair
        composeRule.onNodeWithTag("join_pin_input").performTextInput("2")
        composeRule.waitForIdle()
        assertEquals(1, prewarmCalls)
        assertNull(connectedPin)

        // Typing 4th digit triggers instant connect
        composeRule.onNodeWithTag("join_pin_input").performTextInput("9")
        composeRule.waitForIdle()
        assertEquals("4829", connectedPin)

        // Verify sub-second status transitions render cleanly
        composeRule.runOnIdle {
            state = PinPairingState(
                pin = "4829",
                phase = PinPairingPhase.PIN_MATCHED,
                matchLatencyMs = 120L,
                safetyFingerprint = "A1B2-C3D4"
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("PIN matched (120ms)").assertIsDisplayed()

        composeRule.runOnIdle {
            state = state.copy(phase = PinPairingPhase.ICE_PUNCHING, iceCandidatesSent = 3)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("ICE punching...").assertIsDisplayed()

        composeRule.runOnIdle {
            state = state.copy(phase = PinPairingPhase.TUNNEL_READY, totalLatencyMs = 420L)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Tunnel Ready (420ms)").assertIsDisplayed()
    }
}
