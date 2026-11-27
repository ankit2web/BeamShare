package com.example

import com.example.crypto.E2eeCryptoManager
import com.example.webrtc.SdpCompressor
import com.example.webrtc.SdpHandshakePayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.AEADBadTagException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BeamDropCryptoAndSdpTest {

    @Test
    fun ecdhCompressedPublicKeyAndAesGcmRoundTrip() {
        val host = E2eeCryptoManager()
        val joiner = E2eeCryptoManager()

        val (hostPub, hostSalt) = host.initializeSession(generateSalt = true)
        val (joinerPub, _) = joiner.initializeSession(generateSalt = false)

        // 33-byte SEC1 compressed P-256 key encodes to exactly 44 Base64 chars
        assertEquals(44, hostPub.length)
        assertEquals(44, joinerPub.length)

        joiner.deriveSharedKey(hostPub, hostSalt)
        host.deriveSharedKey(joinerPub, null)

        assertTrue(host.isReady())
        assertTrue(joiner.isReady())
        assertEquals(host.safetyFingerprint, joiner.safetyFingerprint)

        val controlJson = """{"action":"FILE_START","fileId":"abc123","fileName":"report.pdf","fileSize":65536}"""
        val encryptedControl = host.encryptControlJson(controlJson)
        val decryptedControl = joiner.decryptFrame(encryptedControl) as E2eeCryptoManager.DecryptedFrame.Control
        assertEquals(controlJson, decryptedControl.json)

        val plainChunk = ByteArray(64 * 1024) { (it % 251).toByte() }
        val encryptedChunk = joiner.encryptFileChunk("abc123", 0, plainChunk)
        val decryptedChunk = host.decryptFrame(encryptedChunk) as E2eeCryptoManager.DecryptedFrame.FileChunk
        assertEquals("abc123", decryptedChunk.fileId)
        assertEquals(0, decryptedChunk.chunkIndex)
        assertArrayEquals(plainChunk, decryptedChunk.data)
    }

    @Test(expected = AEADBadTagException::class)
    fun tamperedCiphertextIsRejectedByGcmTag() {
        val host = E2eeCryptoManager()
        val joiner = E2eeCryptoManager()

        val (hostPub, hostSalt) = host.initializeSession(generateSalt = true)
        val (joinerPub, _) = joiner.initializeSession(generateSalt = false)
        joiner.deriveSharedKey(hostPub, hostSalt)
        host.deriveSharedKey(joinerPub, null)

        val encrypted = host.encryptControlJson("""{"action":"FILE_END","fileId":"f1"}""")
        encrypted[encrypted.size - 1] = (encrypted[encrypted.size - 1].toInt() xor 0xFF).toByte()
        joiner.decryptFrame(encrypted)
    }

    @Test
    fun compactBase45SdpProducesTinyQrAlphanumericPayload() {
        val host = E2eeCryptoManager()
        val (hostPub, hostSalt) = host.initializeSession(generateSalt = true)

        val sampleSdp = buildString {
            append("v=0\r\n")
            append("o=- 123456 2 IN IP4 127.0.0.1\r\n")
            append("s=-\r\n")
            append("t=0 0\r\n")
            append("a=group:BUNDLE 0\r\n")
            append("m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n")
            append("c=IN IP4 0.0.0.0\r\n")
            append("a=ice-ufrag:AbCd\r\n")
            append("a=ice-pwd:testPassword1234567890AB\r\n")
            append("a=fingerprint:sha-256 00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:01:23:45:67:89:AB:CD:EF:10:20:30:40:50:60:70:80\r\n")
            append("a=setup:actpass\r\n")
            append("a=mid:0\r\n")
            append("a=sctp-port:5000\r\n")
            append("a=candidate:1 1 udp 2113937151 192.168.1.10 54321 typ host generation 0\r\n")
            append("a=candidate:2 1 udp 1686052607 203.0.113.42 41234 typ srflx raddr 192.168.1.10 rport 54321\r\n")
        }

        val payload = SdpHandshakePayload(
            type = "offer",
            sdp = sampleSdp,
            publicKey = hostPub,
            salt = hostSalt
        )

        val compressed = SdpCompressor.compress(payload)
        assertTrue("Expected BD2 compact format, got $compressed", compressed.startsWith("BD2:"))
        assertTrue("Compact QR payload should stay under 260 chars, was ${compressed.length}", compressed.length < 260)

        // Verify strictly QR Alphanumeric character set (no lowercase letters)
        val qrAlphanumeric = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
        assertTrue(compressed.all { it in qrAlphanumeric })

        val restored = SdpCompressor.decompress(compressed)
        assertEquals("offer", restored.type)
        assertEquals(hostPub, restored.publicKey)
        assertEquals(hostSalt, restored.salt)
        assertTrue(restored.sdp.contains("a=ice-ufrag:AbCd"))
        assertTrue(restored.sdp.contains("a=ice-pwd:testPassword1234567890AB"))
        assertTrue(restored.sdp.contains("192.168.1.10 54321 typ host"))
        assertTrue(restored.sdp.contains("203.0.113.42 41234 typ srflx"))
    }

    @Test
    fun pinSignalingTopicDerivationAndEncryptedSdpHandshake() {
        val topic1 = com.example.signaling.NtfySignalingClient.deriveTopic("  team-alpha  ", "4829")
        val topic2 = com.example.signaling.NtfySignalingClient.deriveTopic("team-alpha", "4829")
        assertEquals(topic1, topic2)
        assertTrue(topic1.startsWith("bd_"))
        assertEquals(27, topic1.length) // "bd_" + 24 hex chars

        val host = E2eeCryptoManager()
        val joiner = E2eeCryptoManager()
        val (hostPub, _) = host.initializeSession(generateSalt = false)
        val (joinerPub, _) = joiner.initializeSession(generateSalt = false)
        val nonce = "c2Vzc2lvbk5vbmNlMTIzNA=="

        host.deriveSharedKeyWithPinSecret(joinerPub, "team-alpha", "4829", nonce)
        joiner.deriveSharedKeyWithPinSecret(hostPub, "team-alpha", "4829", nonce)

        assertEquals(host.safetyFingerprint, joiner.safetyFingerprint)

        val offerSdp = "v=0\r\no=- 123 2 IN IP4 127.0.0.1\r\na=ice-ufrag:host\r\n"
        val encOffer = host.encryptSignalingPayload(offerSdp, "OFFER")
        assertEquals(offerSdp, joiner.decryptSignalingPayload(encOffer, "OFFER"))

        val answerSdp = "v=0\r\no=- 456 2 IN IP4 127.0.0.1\r\na=ice-ufrag:peer\r\n"
        val encAnswer = joiner.encryptSignalingPayload(answerSdp, "ANSWER")
        assertEquals(answerSdp, host.decryptSignalingPayload(encAnswer, "ANSWER"))
    }
}
