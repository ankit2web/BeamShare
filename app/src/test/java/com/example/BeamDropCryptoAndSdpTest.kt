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
    fun ecdhAndAesGcmRoundTripBetweenHostAndJoiner() {
        val host = E2eeCryptoManager()
        val joiner = E2eeCryptoManager()

        val (hostPub, hostSalt) = host.initializeSession(generateSalt = true)
        val (joinerPub, _) = joiner.initializeSession(generateSalt = false)

        joiner.deriveSharedKey(hostPub, hostSalt)
        host.deriveSharedKey(joinerPub, null)

        assertTrue(host.isReady())
        assertTrue(joiner.isReady())
        assertEquals(host.safetyFingerprint, joiner.safetyFingerprint)

        // Control JSON round-trip
        val controlJson = """{"action":"FILE_START","fileId":"abc123","fileName":"report.pdf","fileSize":65536}"""
        val encryptedControl = host.encryptControlJson(controlJson)
        val decryptedControl = joiner.decryptFrame(encryptedControl) as E2eeCryptoManager.DecryptedFrame.Control
        assertEquals(controlJson, decryptedControl.json)

        // 64 KB binary chunk round-trip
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
        // Flip a byte in the ciphertext payload
        encrypted[encrypted.size - 1] = (encrypted[encrypted.size - 1].toInt() xor 0xFF).toByte()
        joiner.decryptFrame(encrypted)
    }

    @Test
    fun sdpCompressorCompressesAndRestoresPayload() {
        val sampleSdp = buildString {
            append("v=0\r\n")
            append("o=- 123456 2 IN IP4 127.0.0.1\r\n")
            append("s=-\r\n")
            append("t=0 0\r\n")
            append("a=extmap-allow-mixed\r\n")
            append("a=msid-semantic: WMS\r\n")
            append("m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n")
            append("c=IN IP4 0.0.0.0\r\n")
            append("a=ice-ufrag:testUfrag\r\n")
            append("a=ice-pwd:testPassword1234567890\r\n")
            append("a=candidate:1 1 udp 2113937151 192.168.1.10 54321 typ host\r\n")
        }

        val payload = SdpHandshakePayload(
            type = "offer",
            sdp = sampleSdp,
            publicKey = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEtestKey",
            salt = "randomSaltBase64"
        )

        val compressed = SdpCompressor.compress(payload)
        assertTrue(compressed.startsWith("BD1:"))
        val restored = SdpCompressor.decompress(compressed)

        assertEquals("offer", restored.type)
        assertEquals(payload.publicKey, restored.publicKey)
        assertEquals(payload.salt, restored.salt)
        assertTrue(restored.sdp.contains("a=ice-ufrag:testUfrag"))
        assertTrue(restored.sdp.contains("a=candidate:1 1 udp"))
        assertTrue(!restored.sdp.contains("a=extmap-allow-mixed"))
    }
}
