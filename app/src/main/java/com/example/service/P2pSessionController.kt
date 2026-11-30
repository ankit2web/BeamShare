package com.example.service

import android.content.Context
import com.example.crypto.E2eeCryptoManager
import com.example.transfer.FileTransferManager
import com.example.webrtc.WebRtcManager

/**
 * Process-scoped holder shared between [TransferForegroundService] and UI ViewModels so the active
 * WebRTC PeerConnection, AES-256-GCM session keys, and file transfer streams stay alive across
 * configuration changes and screen-off background execution.
 */
object P2pSessionController {

    @Volatile
    private var initialized = false

    lateinit var cryptoManager: E2eeCryptoManager
        private set

    lateinit var webRtcManager: WebRtcManager
        private set

    lateinit var fileTransferManager: FileTransferManager
        private set

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            cryptoManager = E2eeCryptoManager()
            webRtcManager = WebRtcManager(appContext, cryptoManager)
            fileTransferManager = FileTransferManager(appContext, webRtcManager, cryptoManager)
            webRtcManager.prewarmFactoryAsync()
            initialized = true
        }
    }

    fun endSession(context: Context) {
        if (!initialized) return
        fileTransferManager.reset()
        webRtcManager.disconnect()
        TransferForegroundService.stop(context)
    }
}
