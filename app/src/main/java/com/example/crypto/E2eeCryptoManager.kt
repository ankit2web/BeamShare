package com.example.crypto

import android.util.Base64
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End Encryption manager using ephemeral ECDH (secp256r1) key agreement + HKDF-SHA256
 * to derive a 256-bit AES-GCM session key. Uses SEC1 33-byte compressed EC public keys so QR
 * handshake codes stay compact and easy to scan.
 */
class E2eeCryptoManager {

    companion object {
        const val FRAME_TYPE_CONTROL: Byte = 0x01
        const val FRAME_TYPE_FILE_CHUNK: Byte = 0x02
        const val FRAME_TYPE_CHAT_MSG: Byte = 0x04
        const val FRAME_TYPE_CHAT_STATE: Byte = 0x05

        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val SALT_LENGTH_BYTES = 16
        private const val AES_KEY_LENGTH_BYTES = 32
        private const val HKDF_INFO = "BeamDrop-E2EE-AES256-GCM-v1"

        // NIST P-256 (secp256r1) prime field parameters for SEC1 point decompression
        private val P256_P = BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16)
        private val P256_A = P256_P.subtract(BigInteger.valueOf(3))
        private val P256_B = BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16)
        private val P256_SQRT_EXP = P256_P.add(BigInteger.ONE).shiftRight(2) // (p + 1) / 4 since p ≡ 3 (mod 4)
        private val THREE = BigInteger.valueOf(3)

        /**
         * Encodes a NIST P-256 ECPublicKey as a 33-byte SEC1 compressed point:
         * [0x02 if Y is even else 0x03][32-byte big-endian X].
         */
        fun compressPublicKey(publicKey: ECPublicKey): ByteArray {
            val point = publicKey.w
            val xBytes = toFixedLength32(point.affineX)
            val prefix: Byte = if (point.affineY.testBit(0)) 0x03 else 0x02
            return ByteArray(33).apply {
                this[0] = prefix
                System.arraycopy(xBytes, 0, this, 1, 32)
            }
        }

        /**
         * Decodes either a 33-byte SEC1 compressed P-256 point OR a standard X.509 DER key.
         */
        fun decodePublicKey(keyBytes: ByteArray, curveParams: ECParameterSpec): ECPublicKey {
            val kf = KeyFactory.getInstance("EC")
            if (keyBytes.size == 33 && (keyBytes[0] == 0x02.toByte() || keyBytes[0] == 0x03.toByte())) {
                val isOdd = keyBytes[0] == 0x03.toByte()
                val x = BigInteger(1, keyBytes.copyOfRange(1, 33))
                require(x < P256_P) { "EC point X out of range" }
                // y^2 = x^3 + ax + b (mod p)
                val rhs = x.modPow(THREE, P256_P)
                    .add(P256_A.multiply(x))
                    .add(P256_B)
                    .mod(P256_P)
                val yCandidate = rhs.modPow(P256_SQRT_EXP, P256_P)
                require(yCandidate.modPow(BigInteger.TWO, P256_P) == rhs) {
                    "Invalid P-256 compressed public key point"
                }
                val y = if (yCandidate.testBit(0) == isOdd) yCandidate else P256_P.subtract(yCandidate)
                val spec = ECPublicKeySpec(ECPoint(x, y), curveParams)
                return kf.generatePublic(spec) as ECPublicKey
            }
            return kf.generatePublic(X509EncodedKeySpec(keyBytes)) as ECPublicKey
        }

        private fun toFixedLength32(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            val out = ByteArray(32)
            if (raw.size == 32) {
                System.arraycopy(raw, 0, out, 0, 32)
            } else if (raw.size > 32) {
                // Strip leading sign byte
                System.arraycopy(raw, raw.size - 32, out, 0, 32)
            } else {
                System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
            }
            return out
        }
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
     * Generates a fresh ephemeral EC P-256 keypair (and optional 16-byte random salt for Host).
     * Returns Base64(NO_WRAP) strings of the 33-byte SEC1 compressed public key and optional salt.
     */
    fun initializeSession(generateSalt: Boolean): Pair<String, String?> {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val kp = keyPairGen.generateKeyPair()
        localKeyPair = kp
        sessionKey = null
        safetyFingerprint = ""

        val compressedPub = compressPublicKey(kp.public as ECPublicKey)
        val pubKeyBase64 = Base64.encodeToString(compressedPub, Base64.NO_WRAP)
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
     * Completes ECDH key agreement with the remote peer's public key (33-byte SEC1 compressed or
     * X.509 DER) and derives the 256-bit AES-GCM session key via HKDF-SHA256.
     */
    fun deriveSharedKey(remotePublicKeyBase64: String, remoteSaltBase64: String? = null) {
        val kp = localKeyPair ?: throw IllegalStateException("Local ECDH keypair not initialized")
        val salt = when {
            !remoteSaltBase64.isNullOrBlank() -> Base64.decode(remoteSaltBase64, Base64.NO_WRAP)
            localSalt != null -> localSalt!!
            else -> throw IllegalArgumentException("Missing HKDF salt for key derivation")
        }

        val remoteKeyBytes = Base64.decode(remotePublicKeyBase64, Base64.NO_WRAP)
        val curveParams = (kp.public as ECPublicKey).params
        val remotePublicKey = decodePublicKey(remoteKeyBytes, curveParams)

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

        sharedSecret.fill(0)

        sessionKey = SecretKeySpec(derivedKeyBytes, "AES")
        safetyFingerprint = computeSafetyFingerprint(derivedKeyBytes)
    }

    /**
     * Completes ECDH key agreement for 4-digit PIN signaling by binding the shared Workspace
     * Topic Secret, 4-digit PIN, and per-session nonce into the HKDF-SHA256 salt.
     */
    fun deriveSharedKeyWithPinSecret(
        remotePublicKeyBase64: String,
        topicSecret: String,
        pin: String,
        sessionNonceBase64: String
    ) {
        val kp = localKeyPair ?: throw IllegalStateException("Local ECDH keypair not initialized")
        val saltInput = "beamdrop:hkdf-salt:v1:${topicSecret.trim()}:${pin.trim()}:$sessionNonceBase64"
        val salt = MessageDigest.getInstance("SHA-256").digest(saltInput.toByteArray(Charsets.UTF_8))

        val remoteKeyBytes = Base64.decode(remotePublicKeyBase64, Base64.NO_WRAP)
        val curveParams = (kp.public as ECPublicKey).params
        val remotePublicKey = decodePublicKey(remoteKeyBytes, curveParams)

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

        sharedSecret.fill(0)

        sessionKey = SecretKeySpec(derivedKeyBytes, "AES")
        safetyFingerprint = computeSafetyFingerprint(derivedKeyBytes)
    }

    /**
     * Encrypts a signaling SDP string (OFFER or ANSWER) with AES-256-GCM before transmitting
     * over ntfy.sh so the signaling relay never sees plaintext IPs, ICE credentials, or SDP data.
     */
    fun encryptSignalingPayload(plainText: String, aadLabel: String): String {
        val key = sessionKey ?: throw IllegalStateException("E2EE session key not established")
        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(aadLabel.toByteArray(Charsets.UTF_8))
        val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))

        val combined = ByteArray(iv.size + cipherText.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherText, 0, combined, iv.size, cipherText.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    /**
     * Decrypts and authenticates an AES-256-GCM signaling SDP payload received via ntfy.sh.
     */
    fun decryptSignalingPayload(encodedCipherText: String, aadLabel: String): String {
        val key = sessionKey ?: throw IllegalStateException("E2EE session key not established")
        val raw = Base64.decode(encodedCipherText, Base64.NO_WRAP)
        require(raw.size > GCM_IV_LENGTH_BYTES + 16) { "Encrypted signaling payload too short" }
        val iv = raw.copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val cipherText = raw.copyOfRange(GCM_IV_LENGTH_BYTES, raw.size)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(aadLabel.toByteArray(Charsets.UTF_8))
        val plain = cipher.doFinal(cipherText)
        return String(plain, Charsets.UTF_8)
    }

    fun isReady(): Boolean = sessionKey != null

    /**
     * Encrypts a UTF-8 JSON control message.
     * Wire format: [0x01][12-byte IV][ciphertext + 16-byte GCM tag]
     */
    fun encryptControlJson(json: String): ByteArray =
        encryptTypedJsonFrame(FRAME_TYPE_CONTROL, json)

    /**
     * Encrypts a high-priority P2P chat message (`0x04` CHAT_MSG).
     * Wire format: [0x04][12-byte IV][ciphertext + 16-byte GCM tag]
     */
    fun encryptChatMessageJson(json: String): ByteArray =
        encryptTypedJsonFrame(FRAME_TYPE_CHAT_MSG, json)

    /**
     * Encrypts a high-priority P2P chat state packet (`0x05` CHAT_STATE: typing / read receipt).
     * Wire format: [0x05][12-byte IV][ciphertext + 16-byte GCM tag]
     */
    fun encryptChatStateJson(json: String): ByteArray =
        encryptTypedJsonFrame(FRAME_TYPE_CHAT_STATE, json)

    private fun encryptTypedJsonFrame(frameType: Byte, json: String): ByteArray {
        val key = sessionKey ?: throw IllegalStateException("E2EE session key not established")
        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val aad = byteArrayOf(frameType)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(aad)
        val cipherText = cipher.doFinal(json.toByteArray(Charsets.UTF_8))

        val out = ByteBuffer.allocate(1 + iv.size + cipherText.size)
        out.put(frameType)
        out.put(iv)
        out.put(cipherText)
        return out.array()
    }

    /**
     * Encrypts a single 64 KB binary file chunk.
     * Wire format: [0x02][1-byte fileIdLen][fileId UTF-8][4-byte chunkIndex][12-byte IV][ciphertext + 16-byte tag]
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
     */
    fun decryptFrame(rawFrame: ByteArray): DecryptedFrame {
        val key = sessionKey ?: throw IllegalStateException("E2EE session key not established")
        require(rawFrame.size > 1 + GCM_IV_LENGTH_BYTES + 16) { "Encrypted frame too short" }

        val buffer = ByteBuffer.wrap(rawFrame)
        return when (val frameType = buffer.get()) {
            FRAME_TYPE_CONTROL -> {
                DecryptedFrame.Control(decryptTypedJsonRemainder(buffer, key, FRAME_TYPE_CONTROL))
            }

            FRAME_TYPE_CHAT_MSG -> {
                DecryptedFrame.ChatMessageFrame(decryptTypedJsonRemainder(buffer, key, FRAME_TYPE_CHAT_MSG))
            }

            FRAME_TYPE_CHAT_STATE -> {
                DecryptedFrame.ChatStateFrame(decryptTypedJsonRemainder(buffer, key, FRAME_TYPE_CHAT_STATE))
            }

            FRAME_TYPE_FILE_CHUNK -> {
                val fileIdLen = buffer.get().toInt() and 0xFF
                require(fileIdLen in 1..127 && buffer.remaining() >= fileIdLen + 4 + GCM_IV_LENGTH_BYTES + 16) {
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

    private fun decryptTypedJsonRemainder(
        buffer: ByteBuffer,
        key: SecretKey,
        frameType: Byte
    ): String {
        val iv = ByteArray(GCM_IV_LENGTH_BYTES)
        buffer.get(iv)
        val cipherText = ByteArray(buffer.remaining())
        buffer.get(cipherText)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(byteArrayOf(frameType))
        val plainBytes = cipher.doFinal(cipherText)
        return String(plainBytes, Charsets.UTF_8)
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
        data class ChatMessageFrame(val json: String) : DecryptedFrame()
        data class ChatStateFrame(val json: String) : DecryptedFrame()
    }
}
