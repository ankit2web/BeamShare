package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.transfer.TransferDirection
import com.example.transfer.TransferStatus
import com.example.webrtc.WebRtcConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Android Foreground Service (foregroundServiceType="dataSync") that keeps the WebRTC P2P
 * connection and active encrypted file transfers running reliably when the screen turns off or
 * the user switches apps.
 */
class TransferForegroundService : Service() {

    companion object {
        private const val TAG = "TransferFgService"
        private const val CHANNEL_ID = "beamdrop_p2p_transfer_channel"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "com.example.action.START_P2P_SERVICE"
        private const val ACTION_DISCONNECT = "com.example.action.DISCONNECT_P2P"
        private const val WAKELOCK_TIMEOUT_MS = 30 * 60 * 1000L // 30 minutes max
        private const val MIN_PROGRESS_NOTIFY_INTERVAL_MS = 500L

        fun start(context: Context) {
            try {
                val intent = Intent(context.applicationContext, TransferForegroundService::class.java).apply {
                    action = ACTION_START
                }
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start foreground service; continuing in-process", e)
            }
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context.applicationContext, TransferForegroundService::class.java)
                context.applicationContext.stopService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to stop foreground service", e)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var hasSeenActiveState = false

    override fun onCreate() {
        super.onCreate()
        P2pSessionController.init(applicationContext)
        createNotificationChannel()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always satisfy startForegroundService() contract immediately before any stopSelf()
        val notification = buildNotification(
            title = getString(R.string.service_notification_title),
            content = getString(R.string.service_notification_idle),
            progressPercent = null
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_DISCONNECT) {
            P2pSessionController.fileTransferManager.reset()
            P2pSessionController.webRtcManager.disconnect()
            stopSelf()
            return START_NOT_STICKY
        }

        if (observerJob == null) {
            observerJob = observeSessionAndTransfers()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service dataSync timeout reached; stopping cleanly")
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observerJob?.cancel()
        observerJob = null
        serviceScope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun observeSessionAndTransfers(): Job {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return serviceScope.launch {
            var lastProgressNotifyMs = 0L
            var lastProgressFileId: String? = null
            var lastProgressPct = -1
            var lastModeKey = ""

            combine(
                P2pSessionController.webRtcManager.connectionState,
                P2pSessionController.fileTransferManager.transfers
            ) { connState, transfers ->
                connState to transfers
            }.collect { (connState, transfers) ->
                if (connState !is WebRtcConnectionState.Idle) {
                    hasSeenActiveState = true
                }

                val active = transfers.filter {
                    it.status == TransferStatus.IN_PROGRESS || it.status == TransferStatus.QUEUED
                }
                val current = active.firstOrNull()

                when {
                    current != null -> {
                        val verb = if (current.direction == TransferDirection.SENDING) "Sending" else "Receiving"
                        val pct = (current.progress * 100).toInt().coerceIn(0, 100)
                        val now = System.currentTimeMillis()
                        val modeKey = "active:${active.size}:${current.fileId}"
                        val shouldNotify = modeKey != lastModeKey ||
                            current.fileId != lastProgressFileId ||
                            pct == 100 ||
                            (pct != lastProgressPct && now - lastProgressNotifyMs >= MIN_PROGRESS_NOTIFY_INTERVAL_MS)

                        if (shouldNotify) {
                            lastModeKey = modeKey
                            lastProgressFileId = current.fileId
                            lastProgressPct = pct
                            lastProgressNotifyMs = now
                            val title = "$verb ${current.fileName} ($pct%)"
                            val text = if (active.size > 1) {
                                "AES-256-GCM encrypted • ${active.size} active transfers"
                            } else {
                                "AES-256-GCM encrypted P2P transfer"
                            }
                            safeNotify(nm, buildNotification(title, text, pct))
                        }
                    }

                    connState is WebRtcConnectionState.Connected -> {
                        val modeKey = "connected:${connState.safetyFingerprint}"
                        if (modeKey != lastModeKey) {
                            lastModeKey = modeKey
                            lastProgressFileId = null
                            lastProgressPct = -1
                            safeNotify(
                                nm,
                                buildNotification(
                                    title = "BeamDrop Connected (${connState.safetyFingerprint})",
                                    content = "Encrypted bidirectional WebRTC tunnel ready",
                                    progressPercent = null
                                )
                            )
                        }
                    }

                    connState is WebRtcConnectionState.Idle && hasSeenActiveState -> {
                        stopSelf()
                    }

                    else -> {
                        val modeKey = "pairing"
                        if (modeKey != lastModeKey) {
                            lastModeKey = modeKey
                            lastProgressFileId = null
                            lastProgressPct = -1
                            safeNotify(
                                nm,
                                buildNotification(
                                    title = getString(R.string.service_notification_title),
                                    content = "Pairing peer-to-peer WebRTC tunnel...",
                                    progressPercent = null
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    private fun safeNotify(nm: NotificationManager, notification: Notification) {
        try {
            nm.notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to update transfer notification", e)
        }
    }

    private fun buildNotification(
        title: String,
        content: String,
        progressPercent: Int?
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, TransferForegroundService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPendingIntent = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_beamdrop)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent)
            .addAction(0, getString(R.string.disconnect), disconnectPendingIntent)

        if (progressPercent != null) {
            builder.setProgress(100, progressPercent, false)
        }
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BeamDrop::P2pTransferLock").apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }
}
