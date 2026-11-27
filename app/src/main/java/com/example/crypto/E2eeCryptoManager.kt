package com.example.crypto

import android.util.Base64
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End Encryption manager using ephemeral ECDH (secp256r1) key agreement + HKDF-SHA256
 * to derive a 256-bit AES-GCM session key. Every control JSON frame and every 64 KB binary file
 * chunk crossing the WebRTC DataChannel is encrypted with a fresh 96-bit IV and 128-bit GCM auth tag.
 */
class E2eeCryptoManager {

    companion object {
        const val FRAME_TYPE_CONTROL: Byte = 0x01
        const val FRAME_TYPE_FILE_CHUNK: Byte = 0x02

        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val SALT_LENGTH_BYTES = 16
        private const val AES_KEY_LENGTH_BYTES = 32
        private const val HKDF_INFO = "BeamDrop-E2EE-AES256-GCM-v1"
    }

    private val secureRandom = SecureRandom()
    private var localKeyPair: KeyPair? = null
    private var localSalt: ByteArray? = null

    @Volatile
    private var sessionKey: SecretKey? = null

    @Volatile
    var safetyFingerprint: String = ""
        private set

    /**
     * Generates a fresh ephemeral EC P-256 keypair (and optional random salt for the Host role).
     * Returns Base64(NO_WRAP) strings to embed directly in the out-of-band QR handshake.
     */
    fun initializeSession(generateSalt: Boolean): Pair<String, String?> {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val kp = keyPairGen.generateKeyPair()
        localKeyPair = kp
        sessionKey = null
        safetyFingerprint = ""

        val pubKeyBase64 = Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP)
        val saltBase64 = if (generateSalt) {
            val salt = ByteArray(SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
            localSalt = salt
            Base64.encodeToString(salt, Base64.NO_WRAP)
        } else {
            localSalt = null
            null
        }
        return pubKeyBase64 to saltBase64
    }

    /**
     * Completes ECDH key agreement with the remote peer's X.509 public key and derives the
     * 256-bit AES-GCM session key via HKDF-SHA256.
     */
    fun deriveSharedKey(remotePublicKeyBase64: String, remoteSaltBase64: String? = null) {
        val kp = localKeyPair ?: throw IllegalStateException("Local ECDH keypair not initialized")
        val salt = when {
            !remoteSaltBase64.isNullOrBlank() -> Base64.decode(remoteSaltBase64, Base64.NO_WRAP)
            localSalt != null -> localSalt!!
            else -> throw IllegalArgumentException("Missing HKDF salt for key derivation")
        }

        val remoteKeyBytes = Base64.decode(remotePublicKeyBase64, Base64.NO_WRAP)
        val remotePublicKey = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(remoteKeyBytes))

        val keyAgreement = KeyAgreement.getInstance("ECDH")
        keyAgreement.init(kp.private)
        keyAgreement.doPhase(remotePublicKey, true)
        val sharedSecret = keyAgreement.generateSecret()

        val derivedKeyBytes = hkdfSha256(
            ikm = sharedSecret,
            salt = salt,
            info = HKDF_INFO.toByteArray(Charsets.UTF_8),
            length = AES_KEY_LENGTH_BYTES
        )

        // Wipe intermediate shared secret bytes
        sharedSecret.fill(0)

        sessionKey = SecretKeySpec(derivedKeyBytes, "AES")
        safetyFingerprint = computeSafetyFingerprint(derivedKeyBytes)
    }

    fun isReady(): Boolean = sessionKey != null

    /**
     * Encrypts a UTF-8 JSON control message.
     * Wire format: [0x01][12-byte IV][ciphertext + 16-byte GCM tag]
     * AAD: [0x01]
     */
    fun encryptControlJson(json: String): ByteArray {
        val key = sessionKey ?: throw IllegalStateException("E2EE session key not established")
        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val aad = byteArrayOf(FRAME_TYPE_CONTROL)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(aad)
        val cipherText = cipher.doFinal(json.toByteArray(Charsets.UTF_8))

        val out = ByteBuffer.allocate(1 + iv.size + cipherText.size)
        out.put(FRAME_TYPE_CONTROL)
        out.put(iv)
        out.put(cipherText)
        return out.array()
    }

    /**
     * Encrypts a single 64 KB binary file chunk.
     * Wire format: [0x02][1-byte fileIdLen][fileId UTF-8][4-byte chunkIndex][12-byte IV][ciphertext + 16-byte tag]
     * AAD: [0x02 || fileId UTF-8 || 4-byte chunkIndex]
     */
    fun encryptFileChunk(fileId: String, chunkIndex: Int, plainChunk: ByteArray, length: Int = plainChunk.size): ByteArray {
        val key = sessionKey ?: throw IllegalStateException("E2EE session key not established")
        val fileIdBytes = fileId.toByteArray(Charsets.UTF_8)
        require(fileIdBytes.size in 1..127) { "Invalid fileId length" }

        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val aad = ByteBuffer.allocate(1 + fileIdBytes.size + 4)
            .put(FRAME_TYPE_FILE_CHUNK)
            .put(fileIdBytes)
            .putInt(chunkIndex)
            .array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(aad)
        val cipherText = cipher.doFinal(plainChunk, 0, length)

        val out = ByteBuffer.allocate(1 + 1 + fileIdBytes.size + 4 + iv.size + cipherText.size)
        out.put(FRAME_TYPE_FILE_CHUNK)
        out.put(fileIdBytes.size.toByte())
        out.put(fileIdBytes)
        out.putInt(chunkIndex)
        out.put(iv)
        out.put(cipherText)
        return out.array()
    }

    /**
     * Decrypts and authenticates an incoming WebRTC DataChannel binary frame.
     * Throws AEADBadTagException if tampered or corrupted.
     */
    fun decryptFrame(rawFrame: ByteArray): DecryptedFrame {
        val key = sessionKey ?: throw IllegalStateException("E2EE session key not established")
        require(rawFrame.size > 1 + GCM_IV_LENGTH_BYTES + 16) { "Encrypted frame too short" }

        val buffer = ByteBuffer.wrap(rawFrame)
        return when (val frameType = buffer.get()) {
            FRAME_TYPE_CONTROL -> {
                val iv = ByteArray(GCM_IV_LENGTH_BYTES)
                buffer.get(iv)
                val cipherText = ByteArray(buffer.remaining())
                buffer.get(cipherText)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                cipher.updateAAD(byteArrayOf(FRAME_TYPE_CONTROL))
                val plainBytes = cipher.doFinal(cipherText)
                DecryptedFrame.Control(String(plainBytes, Charsets.UTF_8))
            }

            FRAME_TYPE_FILE_CHUNK -> {
                val fileIdLen = buffer.get().toInt() and 0xFF
                require(fileIdLen in 1..127 && buffer.remaining() > fileIdLen + 4 + GCM_IV_LENGTH_BYTES + 16) {
                    "Malformed encrypted chunk header"
                }
                val fileIdBytes = ByteArray(fileIdLen)
                buffer.get(fileIdBytes)
                val chunkIndex = buffer.int
                val iv = ByteArray(GCM_IV_LENGTH_BYTES)
                buffer.get(iv)
                val cipherText = ByteArray(buffer.remaining())
                buffer.get(cipherText)

                val aad = ByteBuffer.allocate(1 + fileIdBytes.size + 4)
                    .put(FRAME_TYPE_FILE_CHUNK)
                    .put(fileIdBytes)
                    .putInt(chunkIndex)
                    .array()

                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                cipher.updateAAD(aad)
                val plainBytes = cipher.doFinal(cipherText)
                DecryptedFrame.FileChunk(
                    fileId = String(fileIdBytes, Charsets.UTF_8),
                    chunkIndex = chunkIndex,
                    data = plainBytes
                )
            }

            else -> throw IllegalArgumentException("Unknown encrypted frame type: $frameType")
        }
    }

    fun clear() {
        localKeyPair = null
        localSalt?.fill(0)
        localSalt = null
        sessionKey = null
        safetyFingerprint = ""
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val hmacExtract = Mac.getInstance("HmacSHA256")
        hmacExtract.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = hmacExtract.doFinal(ikm)

        val hmacExpand = Mac.getInstance("HmacSHA256")
        hmacExpand.init(SecretKeySpec(prk, "HmacSHA256"))
        val result = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter: Byte = 1
        while (offset < length) {
            hmacExpand.reset()
            hmacExpand.update(t)
            hmacExpand.update(info)
            hmacExpand.update(counter)
            t = hmacExpand.doFinal()
            val toCopy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, result, offset, toCopy)
            offset += toCopy
            counter++
        }
        prk.fill(0)
        return result
    }

    private fun computeSafetyFingerprint(keyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
        val hex = digest.take(4).joinToString("") { "%02X".format(it) }
        return "${hex.substring(0, 4)}-${hex.substring(4, 8)}"
    }

    sealed class DecryptedFrame {
        data class Control(val json: String) : DecryptedFrame()
        data class FileChunk(val fileId: String, val chunkIndex: Int, val data: ByteArray) : DecryptedFrame()
    }
}
