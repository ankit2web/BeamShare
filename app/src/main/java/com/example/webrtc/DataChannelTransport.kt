package com.example.webrtc

import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction over a WebRTC RTCDataChannel transport used by [com.example.transfer.FileTransferManager].
 * Enables deterministic end-to-end JVM/Robolectric testing of encryption, framing, ordering,
 * backpressure, and disconnect recovery without requiring native WebRTC binaries.
 */
interface DataChannelTransport {
    val bufferedAmountFlow: StateFlow<Long>
    var onBinaryFrameReceived: ((ByteArray) -> Unit)?
    var onChannelClosed: (() -> Unit)?

    fun sendBinaryFrame(bytes: ByteArray): Boolean
    fun currentBufferedAmount(): Long
    fun isDataChannelOpen(): Boolean
}
