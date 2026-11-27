package com.example.webrtc

import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Compact SDP payload exchanged out-of-band via QR codes (or clipboard fallback).
 * Carries the WebRTC SDP Offer/Answer plus the ephemeral ECDH public key (and Host HKDF salt)
 * so both peers authenticate and establish an AES-256-GCM session key without any server.
 */
data class SdpHandshakePayload(
    val type: String, // "offer" or "answer"
    val sdp: String,
    val publicKey: String,
    val salt: String? = null
)

object SdpCompressor {

    private const val PAYLOAD_PREFIX = "BD1:"
    private const val MAX_DECOMPRESSED_BYTES = 64 * 1024 // 64 KB cap against GZIP bombs

    /**
     * Trims non-essential SDP attributes (e.g. redundant extmap/empty msid lines) while preserving
     * all DTLS fingerprints, ICE credentials, SCTP DataChannel params, and ICE candidates,
     * then GZIP-compresses and Base64(NO_WRAP)-encodes the JSON payload for dense QR readability.
     */
    fun compress(payload: SdpHandshakePayload): String {
        val compactSdp = stripRedundantSdpAttributes(payload.sdp)
        val json = JSONObject().apply {
            put("type", payload.type)
            put("sdp", compactSdp)
            put("k", payload.publicKey)
            if (!payload.salt.isNullOrBlank()) {
                put("s", payload.salt)
            }
        }.toString()

        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzip ->
            gzip.write(json.toByteArray(Charsets.UTF_8))
        }
        val base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        return PAYLOAD_PREFIX + base64
    }

    /**
     * Decodes a Base64(NO_WRAP) + GZIP-compressed QR/pasted session string back into an
     * [SdpHandshakePayload]. Enforces a strict decompressed size limit for safety.
     */
    fun decompress(encoded: String): SdpHandshakePayload {
        val trimmed = encoded.trim()
        require(trimmed.isNotEmpty()) { "Session code is empty" }

        val rawBase64 = if (trimmed.startsWith(PAYLOAD_PREFIX)) {
            trimmed.removePrefix(PAYLOAD_PREFIX)
        } else {
            trimmed
        }

        val compressedBytes = try {
            Base64.decode(rawBase64, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid Base64 session code", e)
        }

        val decompressedBytes = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(compressedBytes)).use { gzip ->
            val buffer = ByteArray(2048)
            var totalRead = 0
            while (true) {
                val read = gzip.read(buffer)
                if (read == -1) break
                totalRead += read
                if (totalRead > MAX_DECOMPRESSED_BYTES) {
                    throw IllegalArgumentException("Session payload exceeds safety size limit")
                }
                decompressedBytes.write(buffer, 0, read)
            }
        }

        val json = JSONObject(decompressedBytes.toString(Charsets.UTF_8.name()))
        val type = json.optString("type", "").lowercase()
        val sdp = json.optString("sdp", "")
        val pubKey = json.optString("k", "")
        val salt = json.optString("s", "").ifBlank { null }

        require(type == "offer" || type == "answer") { "Invalid SDP type: $type" }
        require(sdp.isNotBlank() && sdp.contains("v=0")) { "Malformed SDP content" }
        require(pubKey.isNotBlank()) { "Missing E2EE public key in session code" }

        return SdpHandshakePayload(
            type = type,
            sdp = sdp,
            publicKey = pubKey,
            salt = salt
        )
    }

    /**
     * Strips redundant SDP lines not needed for an SCTP RTCDataChannel while preserving
     * exact CRLF line endings required by WebRTC's SDP parser.
     */
    internal fun stripRedundantSdpAttributes(rawSdp: String): String {
        val lines = rawSdp.replace("\r\n", "\n").split("\n")
        val kept = ArrayList<String>(lines.size)
        for (line in lines) {
            if (line.isBlank()) continue
            val drop = line.startsWith("a=extmap-allow-mixed") ||
                line.startsWith("a=msid-semantic:") ||
                line.startsWith("a=rtcp-") ||
                line.contains(" typ candidate") // never occurs normally, safeguard
            if (!drop) {
                kept.add(line)
            }
        }
        return kept.joinToString("\r\n") + "\r\n"
    }
}
