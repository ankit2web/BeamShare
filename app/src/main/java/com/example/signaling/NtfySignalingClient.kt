package com.example.signaling

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

enum class SignalType {
    HELLO,
    OFFER,
    ANSWER
}

data class SignalingEnvelope(
    val type: SignalType,
    val senderId: String,
    val pubKey: String,
    val nonce: String,
    val encryptedSdp: String? = null
)

sealed class SseEvent {
    data object Connected : SseEvent()
    data class Message(val envelope: SignalingEnvelope) : SseEvent()
}

/**
 * Lightweight ntfy.sh Server-Sent Events (SSE) signaling client built with OkHttp.
 * Only transmits ephemeral ECDH public keys and AES-256-GCM encrypted WebRTC Offer/Answer SDPs.
 * Closes the SSE stream immediately once the peer-to-peer RTCDataChannel opens.
 */
class NtfySignalingClient {

    companion object {
        private const val TAG = "NtfySignalingClient"
        private const val MAX_SSE_LINE_LENGTH = 65_536
        private val PLAIN_TEXT_MEDIA_TYPE = "text/plain; charset=utf-8".toMediaType()

        /**
         * Derives a private, unguessable ntfy topic from the shared Workspace Topic Secret and
         * 4-digit pairing PIN: "bd_" + sha256("beamdrop:v1:" + topicSecret.trim() + ":" + pin).take(24)
         */
        fun deriveTopic(topicSecret: String, pin: String): String {
            val effectiveSecret = topicSecret.trim().ifBlank { "beamdrop-public" }
            val input = "beamdrop:v1:$effectiveSecret:${pin.trim()}"
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }
            return "bd_${hex.take(24)}"
        }

        fun normalizeBaseUrl(rawUrl: String): String {
            val cleaned = rawUrl.trim().trimEnd('/').ifBlank { "https://ntfy.sh" }
            val uri = URI(cleaned)
            val scheme = uri.scheme?.lowercase()
            require((scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()) {
                "Invalid ntfy server URL"
            }
            return cleaned
        }
    }

    // Dedicated OkHttpClient with infinite readTimeout for SSE streaming
    private val sseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // Separate short-timeout client for publishing POST packets
    private val postClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val activeSseCall = AtomicReference<Call?>(null)

    /**
     * Opens a Server-Sent Events stream (`GET <serverUrl>/<topic>/sse?since=10s`) on Dispatchers.IO,
     * emitting [SseEvent.Connected] once open and [SseEvent.Message] for every valid remote peer
     * signal (automatically filtering out messages matching [localSenderId]).
     */
    fun listenSse(
        serverUrl: String,
        topic: String,
        localSenderId: String
    ): Flow<SseEvent> = callbackFlow {
        val baseUrl = normalizeBaseUrl(serverUrl)
        val sseUrl = "$baseUrl/$topic/sse?since=10s"

        val request = Request.Builder()
            .url(sseUrl)
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        val call = sseClient.newCall(request)
        activeSseCall.getAndSet(call)?.cancel()

        val seenNtfyIds = HashSet<String>()

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Signaling server returned HTTP ${response.code}")
                }
                val source = response.body?.source()
                    ?: throw IOException("Empty SSE response stream")

                trySend(SseEvent.Connected)

                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (line.length > MAX_SSE_LINE_LENGTH) continue
                    if (!line.startsWith("data:")) continue

                    val dataPayload = line.removePrefix("data:").trim()
                    if (dataPayload.isEmpty()) continue

                    val parsed = parseNtfySseData(
                        rawDataJson = dataPayload,
                        localSenderId = localSenderId,
                        seenIds = seenNtfyIds
                    )
                    if (parsed != null) {
                        trySend(SseEvent.Message(parsed))
                    }
                }
            }
            close()
        } catch (e: Exception) {
            if (call.isCanceled()) {
                close()
            } else {
                Log.w(TAG, "SSE stream closed with error: ${e.message}")
                close(e)
            }
        } finally {
            activeSseCall.compareAndSet(call, null)
        }

        awaitClose {
            call.cancel()
            activeSseCall.compareAndSet(call, null)
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Publishes a signaling JSON envelope to `POST <serverUrl>/<topic>`.
     */
    suspend fun publishSignal(
        serverUrl: String,
        topic: String,
        envelope: SignalingEnvelope
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = normalizeBaseUrl(serverUrl)
            val json = JSONObject().apply {
                put("t", envelope.type.name)
                put("sid", envelope.senderId)
                put("k", envelope.pubKey)
                put("n", envelope.nonce)
                if (!envelope.encryptedSdp.isNullOrBlank()) {
                    put("e", envelope.encryptedSdp)
                }
            }.toString()

            val request = Request.Builder()
                .url("$baseUrl/$topic")
                .post(json.toRequestBody(PLAIN_TEXT_MEDIA_TYPE))
                .build()

            postClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Failed to publish signal (HTTP ${response.code})")
                }
            }
        }
    }

    /**
     * Immediately closes any open SSE connection (called as soon as RTCDataChannel opens).
     */
    fun closeActiveSse() {
        activeSseCall.getAndSet(null)?.cancel()
    }

    /**
     * Releases all active calls & idle connections on ViewModel.onCleared().
     */
    fun shutdown() {
        closeActiveSse()
        sseClient.dispatcher.cancelAll()
        postClient.dispatcher.cancelAll()
    }

    private fun parseNtfySseData(
        rawDataJson: String,
        localSenderId: String,
        seenIds: MutableSet<String>
    ): SignalingEnvelope? {
        return try {
            val ntfyObj = JSONObject(rawDataJson)
            if (ntfyObj.optString("event") != "message") return null

            val msgId = ntfyObj.optString("id", "")
            if (msgId.isNotEmpty() && !seenIds.add(msgId)) return null

            val bodyStr = ntfyObj.optString("message", "").trim()
            if (!bodyStr.startsWith("{")) return null

            val payload = JSONObject(bodyStr)
            val senderId = payload.optString("sid", "")
            if (senderId.isBlank() || senderId == localSenderId) return null

            val typeStr = payload.optString("t", "")
            val type = SignalType.entries.firstOrNull { it.name == typeStr } ?: return null
            val pubKey = payload.optString("k", "")
            val nonce = payload.optString("n", "")
            if (pubKey.isBlank() || nonce.isBlank()) return null

            SignalingEnvelope(
                type = type,
                senderId = senderId,
                pubKey = pubKey,
                nonce = nonce,
                encryptedSdp = payload.optString("e", "").ifBlank { null }
            )
        } catch (_: Exception) {
            null
        }
    }
}
