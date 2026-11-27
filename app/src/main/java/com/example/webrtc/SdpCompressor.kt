package com.example.webrtc

import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.ByteBuffer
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

/**
 * Ultra-compact SDP serializer & compressor optimized for effortless phone-camera QR scanning:
 *
 * - Primary format (`BD2:`): Extracts only the variable fields of a WebRTC DataChannel SDP
 *   (`ice-ufrag`, `ice-pwd`, 32-byte raw SHA-256 DTLS fingerprint, `setup`, `mid`, `sctp-port`,
 *   and up to 4 deduplicated UDP ICE candidates in raw IPv4/IPv6 binary), packs them alongside
 *   the 33-byte SEC1 ECDH key + optional 16-byte salt (~120-135 bytes total), and encodes using
 *   RFC 9285 Base45 (100% QR Alphanumeric Mode -> QR Version 6-7 with large, crisp pixels!).
 * - Fallback format (`BD1:`): GZIP + Base64(NO_WRAP) of stripped JSON SDP for non-standard SDPs.
 */
object SdpCompressor {

    private const val PREFIX_COMPACT_BASE45 = "BD2:"
    private const val PREFIX_GZIP_BASE64 = "BD1:"
    private const val MAX_DECOMPRESSED_BYTES = 64 * 1024 // 64 KB cap against GZIP bombs
    private const val MAX_CANDIDATES_IN_QR = 4

    // RFC 9285 Base45 alphabet — every character is inside QR Code Alphanumeric Mode (5.5 bits/char)
    private const val BASE45_CHARSET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

    private data class CompactCandidate(
        val isSrflx: Boolean, // false = host, true = srflx
        val ipBytes: ByteArray, // 4 bytes IPv4 or 16 bytes IPv6
        val port: Int
    )

    fun compress(payload: SdpHandshakePayload): String {
        val compact = tryPackCompactBinary(payload)
        if (compact != null) {
            return PREFIX_COMPACT_BASE45 + encodeBase45(compact)
        }
        return compressLegacyGzip(payload)
    }

    fun decompress(encoded: String): SdpHandshakePayload {
        val trimmed = encoded.trim()
        require(trimmed.isNotEmpty()) { "Session code is empty" }

        return when {
            trimmed.startsWith(PREFIX_COMPACT_BASE45) -> {
                val binary = decodeBase45(trimmed.removePrefix(PREFIX_COMPACT_BASE45))
                unpackCompactBinary(binary)
            }
            else -> decompressLegacyGzip(trimmed)
        }
    }

    private fun tryPackCompactBinary(payload: SdpHandshakePayload): ByteArray? {
        return try {
            val lines = payload.sdp.replace("\r\n", "\n").split("\n")
            var ufrag = ""
            var pwd = ""
            var fingerprintHex = ""
            var setup = if (payload.type == "offer") "actpass" else "active"
            var mid = "0"
            var sctpPort = 5000
            val rawCandidates = mutableListOf<CompactCandidate>()
            val seenEndpoints = HashSet<String>()

            for (line in lines) {
                when {
                    line.startsWith("a=ice-ufrag:") -> ufrag = line.removePrefix("a=ice-ufrag:").trim()
                    line.startsWith("a=ice-pwd:") -> pwd = line.removePrefix("a=ice-pwd:").trim()
                    line.startsWith("a=fingerprint:sha-256 ") -> {
                        fingerprintHex = line.removePrefix("a=fingerprint:sha-256 ").trim()
                    }
                    line.startsWith("a=setup:") -> setup = line.removePrefix("a=setup:").trim()
                    line.startsWith("a=mid:") -> mid = line.removePrefix("a=mid:").trim()
                    line.startsWith("a=sctp-port:") -> {
                        sctpPort = line.removePrefix("a=sctp-port:").trim().toIntOrNull() ?: 5000
                    }
                    line.startsWith("a=candidate:") -> {
                        parseUdpCandidate(line)?.let { cand ->
                            val key = "${cand.isSrflx}:${cand.ipBytes.contentHashCode()}:${cand.port}"
                            if (seenEndpoints.add(key)) {
                                rawCandidates.add(cand)
                            }
                        }
                    }
                }
            }

            if (ufrag.isBlank() || pwd.isBlank() || fingerprintHex.isBlank()) return null

            val fpBytes = hexColonsToBytes(fingerprintHex)
            if (fpBytes.size != 32) return null

            val pubKeyBytes = Base64.decode(payload.publicKey, Base64.NO_WRAP)
            if (pubKeyBytes.size > 127) return null
            val saltBytes = payload.salt?.let { Base64.decode(it, Base64.NO_WRAP) } ?: ByteArray(0)
            if (saltBytes.size > 64) return null

            // Prioritize srflx IPv4 + host IPv4 first, then IPv6, capped at MAX_CANDIDATES_IN_QR
            val selectedCandidates = selectBestCandidates(rawCandidates)
            val ufragBytes = ufrag.toByteArray(Charsets.US_ASCII)
            val pwdBytes = pwd.toByteArray(Charsets.US_ASCII)
            val midBytes = mid.toByteArray(Charsets.US_ASCII)
            if (ufragBytes.size > 64 || pwdBytes.size > 127 || midBytes.size > 32) return null

            val setupCode = when (setup) {
                "actpass" -> 0
                "active" -> 1
                "passive" -> 2
                else -> 0
            }
            val flags = (if (payload.type == "answer") 1 else 0) or
                (setupCode shl 1) or
                (if (saltBytes.isNotEmpty()) (1 shl 3) else 0)

            val out = ByteArrayOutputStream(160)
            out.write(flags)
            out.write((sctpPort ushr 8) and 0xFF)
            out.write(sctpPort and 0xFF)

            out.write(midBytes.size)
            out.write(midBytes)

            out.write(ufragBytes.size)
            out.write(ufragBytes)

            out.write(pwdBytes.size)
            out.write(pwdBytes)

            out.write(fpBytes) // 32 bytes

            out.write(pubKeyBytes.size)
            out.write(pubKeyBytes) // 33 bytes for SEC1 compressed P-256

            if (saltBytes.isNotEmpty()) {
                out.write(saltBytes.size)
                out.write(saltBytes) // 16 bytes
            }

            out.write(selectedCandidates.size)
            for (cand in selectedCandidates) {
                val isIpv6 = cand.ipBytes.size == 16
                val candFlags = (if (cand.isSrflx) 1 else 0) or (if (isIpv6) 2 else 0)
                out.write(candFlags)
                out.write(cand.ipBytes)
                out.write((cand.port ushr 8) and 0xFF)
                out.write(cand.port and 0xFF)
            }
            out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun unpackCompactBinary(data: ByteArray): SdpHandshakePayload {
        require(data.size in 60..2048) { "Invalid compact session code size" }
        val buf = ByteBuffer.wrap(data)

        val flags = buf.get().toInt() and 0xFF
        val type = if ((flags and 1) == 1) "answer" else "offer"
        val setup = when ((flags ushr 1) and 0x03) {
            0 -> "actpass"
            1 -> "active"
            2 -> "passive"
            else -> "actpass"
        }
        val hasSalt = ((flags ushr 3) and 1) == 1

        val sctpPort = buf.short.toInt() and 0xFFFF

        val mid = readAsciiString(buf)
        val ufrag = readAsciiString(buf)
        val pwd = readAsciiString(buf)

        val fpBytes = ByteArray(32)
        buf.get(fpBytes)
        val fingerprint = fpBytes.joinToString(":") { "%02X".format(it) }

        val pubKeyLen = buf.get().toInt() and 0xFF
        val pubKeyBytes = ByteArray(pubKeyLen)
        buf.get(pubKeyBytes)
        val pubKeyBase64 = Base64.encodeToString(pubKeyBytes, Base64.NO_WRAP)

        val saltBase64 = if (hasSalt) {
            val saltLen = buf.get().toInt() and 0xFF
            val saltBytes = ByteArray(saltLen)
            buf.get(saltBytes)
            Base64.encodeToString(saltBytes, Base64.NO_WRAP)
        } else {
            null
        }

        val candCount = buf.get().toInt() and 0xFF
        require(candCount <= 16) { "Too many ICE candidates in session code" }

        val sdp = buildString {
            append("v=0\r\n")
            append("o=- 4611731400430051336 2 IN IP4 127.0.0.1\r\n")
            append("s=-\r\n")
            append("t=0 0\r\n")
            append("a=group:BUNDLE ").append(mid).append("\r\n")
            append("m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n")
            append("c=IN IP4 0.0.0.0\r\n")
            append("a=ice-ufrag:").append(ufrag).append("\r\n")
            append("a=ice-pwd:").append(pwd).append("\r\n")
            append("a=ice-options:trickle\r\n")
            append("a=fingerprint:sha-256 ").append(fingerprint).append("\r\n")
            append("a=setup:").append(setup).append("\r\n")
            append("a=mid:").append(mid).append("\r\n")
            append("a=sctp-port:").append(sctpPort).append("\r\n")
            append("a=max-message-size:262144\r\n")

            for (i in 0 until candCount) {
                val candFlags = buf.get().toInt() and 0xFF
                val isSrflx = (candFlags and 1) == 1
                val isIpv6 = (candFlags and 2) == 2
                val ipLen = if (isIpv6) 16 else 4
                val ipBytes = ByteArray(ipLen)
                buf.get(ipBytes)
                val port = buf.short.toInt() and 0xFFFF
                val ipStr = InetAddress.getByAddress(ipBytes).hostAddress ?: continue
                if (isSrflx) {
                    val raddr = if (isIpv6) "::" else "0.0.0.0"
                    append("a=candidate:").append(i + 1)
                        .append(" 1 udp 1686052607 ")
                        .append(ipStr).append(' ').append(port)
                        .append(" typ srflx raddr ").append(raddr).append(" rport 0\r\n")
                } else {
                    append("a=candidate:").append(i + 1)
                        .append(" 1 udp 2122260223 ")
                        .append(ipStr).append(' ').append(port)
                        .append(" typ host\r\n")
                }
            }
        }

        return SdpHandshakePayload(
            type = type,
            sdp = sdp,
            publicKey = pubKeyBase64,
            salt = saltBase64
        )
    }

    private fun parseUdpCandidate(line: String): CompactCandidate? {
        // Format: a=candidate:<foundation> <component> <protocol> <priority> <ip> <port> typ <type> ...
        val parts = line.removePrefix("a=candidate:").trim().split(Regex("\\s+"))
        if (parts.size < 8) return null
        val component = parts[1]
        val protocol = parts[2].lowercase()
        val ipStr = parts[4]
        val port = parts[5].toIntOrNull() ?: return null
        val typIdx = parts.indexOf("typ")
        if (component != "1" || protocol != "udp" || typIdx < 0 || typIdx + 1 >= parts.size) return null

        val candType = parts[typIdx + 1].lowercase()
        if (candType != "host" && candType != "srflx") return null
        if (port !in 1..65535) return null
        // Skip mDNS hostnames (e.g. xxx.local) since numeric IPs pack in 4/16 bytes
        if (ipStr.endsWith(".local", ignoreCase = true)) return null

        val addr = try {
            InetAddress.getByName(ipStr)
        } catch (_: Exception) {
            return null
        }

        // Skip loopback and link-local addresses that cannot traverse networks
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) return null

        val ipBytes = when (addr) {
            is Inet4Address -> addr.address
            is Inet6Address -> addr.address
            else -> return null
        }
        return CompactCandidate(
            isSrflx = candType == "srflx",
            ipBytes = ipBytes,
            port = port
        )
    }

    private fun selectBestCandidates(all: List<CompactCandidate>): List<CompactCandidate> {
        val srflxV4 = all.filter { it.isSrflx && it.ipBytes.size == 4 }
        val hostV4 = all.filter { !it.isSrflx && it.ipBytes.size == 4 }
        val srflxV6 = all.filter { it.isSrflx && it.ipBytes.size == 16 }
        val hostV6 = all.filter { !it.isSrflx && it.ipBytes.size == 16 }

        val picked = mutableListOf<CompactCandidate>()
        picked.addAll(hostV4.take(2))
        picked.addAll(srflxV4.take(2))
        if (picked.size < MAX_CANDIDATES_IN_QR) {
            picked.addAll(srflxV6.take(MAX_CANDIDATES_IN_QR - picked.size))
        }
        if (picked.size < MAX_CANDIDATES_IN_QR) {
            picked.addAll(hostV6.take(MAX_CANDIDATES_IN_QR - picked.size))
        }
        return picked.take(MAX_CANDIDATES_IN_QR)
    }

    private fun readAsciiString(buf: ByteBuffer): String {
        val len = buf.get().toInt() and 0xFF
        val bytes = ByteArray(len)
        buf.get(bytes)
        return String(bytes, Charsets.US_ASCII)
    }

    private fun hexColonsToBytes(hexWithColons: String): ByteArray {
        val clean = hexWithColons.replace(":", "").trim()
        require(clean.length % 2 == 0) { "Invalid hex fingerprint length" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    /**
     * RFC 9285 Base45 encoder (produces strictly QR Alphanumeric Mode characters).
     */
    internal fun encodeBase45(input: ByteArray): String {
        val sb = StringBuilder((input.size * 3) / 2 + 2)
        var i = 0
        while (i < input.size) {
            if (i + 1 < input.size) {
                val x = ((input[i].toInt() and 0xFF) shl 8) or (input[i + 1].toInt() and 0xFF)
                val e = x / (45 * 45)
                val rem = x % (45 * 45)
                val d = rem / 45
                val c = rem % 45
                sb.append(BASE45_CHARSET[c])
                sb.append(BASE45_CHARSET[d])
                sb.append(BASE45_CHARSET[e])
                i += 2
            } else {
                val x = input[i].toInt() and 0xFF
                val d = x / 45
                val c = x % 45
                sb.append(BASE45_CHARSET[c])
                sb.append(BASE45_CHARSET[d])
                i += 1
            }
        }
        return sb.toString()
    }

    /**
     * RFC 9285 Base45 decoder.
     */
    internal fun decodeBase45(encoded: String): ByteArray {
        val out = ByteArrayOutputStream((encoded.length * 2) / 3 + 2)
        var i = 0
        while (i < encoded.length) {
            val remaining = encoded.length - i
            require(remaining >= 2) { "Truncated Base45 session code" }
            val c = base45Index(encoded[i])
            val d = base45Index(encoded[i + 1])
            if (remaining >= 3) {
                val e = base45Index(encoded[i + 2])
                val x = c + d * 45 + e * 45 * 45
                require(x <= 0xFFFF) { "Base45 triplet overflow" }
                out.write((x ushr 8) and 0xFF)
                out.write(x and 0xFF)
                i += 3
            } else {
                val x = c + d * 45
                require(x <= 0xFF) { "Base45 pair overflow" }
                out.write(x)
                i += 2
            }
        }
        return out.toByteArray()
    }

    private fun base45Index(ch: Char): Int {
        val idx = BASE45_CHARSET.indexOf(ch)
        require(idx >= 0) { "Invalid Base45 character: $ch" }
        return idx
    }

    // --- Legacy GZIP + Base64(NO_WRAP) fallback (BD1:) ---

    private fun compressLegacyGzip(payload: SdpHandshakePayload): String {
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
        return PREFIX_GZIP_BASE64 + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private fun decompressLegacyGzip(trimmed: String): SdpHandshakePayload {
        val rawBase64 = trimmed.removePrefix(PREFIX_GZIP_BASE64)
        val compressedBytes = try {
            Base64.decode(rawBase64, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid session code format", e)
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

        return SdpHandshakePayload(type = type, sdp = sdp, publicKey = pubKey, salt = salt)
    }

    internal fun stripRedundantSdpAttributes(rawSdp: String): String {
        val lines = rawSdp.replace("\r\n", "\n").split("\n")
        val kept = ArrayList<String>(lines.size)
        for (line in lines) {
            if (line.isBlank()) continue
            val drop = line.startsWith("a=extmap-allow-mixed") ||
                line.startsWith("a=msid-semantic:") ||
                line.startsWith("a=rtcp-")
            if (!drop) {
                kept.add(line)
            }
        }
        return kept.joinToString("\r\n") + "\r\n"
    }
}
