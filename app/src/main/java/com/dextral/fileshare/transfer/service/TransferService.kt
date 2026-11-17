package com.dextral.fileshare.transfer.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.dextral.fileshare.FileShareApp
import com.dextral.fileshare.R
import com.dextral.fileshare.transfer.session.SessionPhase
import com.dextral.fileshare.transfer.session.SessionRole
import com.dextral.fileshare.transfer.session.SessionState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the process alive (and the hotspot/server/download running) while a session is active.
 * It only mirrors [com.dextral.fileshare.transfer.session.TransferSessionManager.state] into a notification.
 */
class TransferService : LifecycleService() {
    private var lastStartId = 0
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    /**
     * Keeps Wi-Fi and the CPU awake while a session is active, so Doze / Wi-Fi power save don't
     * starve the server or let the hotspot idle out while the screen is off.
     */
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wifiLock?.isHeld != true) {
            val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "FileShare:transfer").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        if (wakeLock?.isHeld != true) {
            val pm = getSystemService(android.os.PowerManager::class.java)
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "FileShare:transfer").apply {
                setReferenceCounted(false)
                acquire(MAX_WAKE_MS)
            }
        }
    }

    private fun releaseLocks() {
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        wakeLock = null
    }

    override fun onDestroy() {
        releaseLocks()
        super.onDestroy()
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        startInForeground(buildNotification(SessionState(phase = SessionPhase.PREPARING)))
        val manager = (application as FileShareApp).container.sessionManager
        lifecycleScope.launch {
            var wasActive = false
            manager.state.collectLatest { s ->
                if (wasActive && s.phase == SessionPhase.COMPLETED) notifyReceived(s)
                wasActive = s.phase.isActive
                if (!s.phase.isActive) {
                    releaseLocks()
                    ServiceCompat.stopForeground(this@TransferService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    // Only stop if no newer start request arrived (a new session may already be starting).
                    stopSelf(lastStartId)
                } else {
                    acquireLocks()
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(s))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        val manager = (application as FileShareApp).container.sessionManager
        // Every startForegroundService() must be answered with startForeground(), even when this
        // instance is already running (a new session started right as the previous one ended).
        startInForeground(buildNotification(manager.state.value))
        if (intent?.action == ACTION_STOP) {
            manager.stop()
        } else if (!manager.state.value.phase.isActive) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /**
     * "Files received" with an Open action. One file: opens it via the app (so .apk/.apks and
     * "no app can open this" are handled the same way as a tap in the list). Several: opens History.
     */
    private fun notifyReceived(s: SessionState) {
        val received = s.items.filter { it.incoming && it.savedUri != null && it.status == com.dextral.fileshare.transfer.session.ItemStatus.DONE }
        if (received.isEmpty()) return
        val launch = (packageManager.getLaunchIntentForPackage(packageName) ?: return)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val single = received.singleOrNull()
        if (single != null) {
            launch.putExtra(EXTRA_OPEN_URI, single.savedUri).putExtra(EXTRA_OPEN_MIME, single.mime).putExtra(EXTRA_OPEN_NAME, single.name)
        } else {
            launch.putExtra(EXTRA_SHOW_HISTORY, true)
        }
        val pi = PendingIntent.getActivity(this, 2, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = if (single != null) getString(R.string.notif_received_one, single.name) else getString(R.string.notif_received_many, received.size)
        val n = NotificationCompat.Builder(this, DONE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setContentTitle(getString(R.string.notif_received_title))
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .addAction(0, getString(R.string.open), pi)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(DONE_NOTIFICATION_ID, n) }
    }

    private fun startInForeground(n: android.app.Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }

    private fun buildNotification(s: SessionState): android.app.Notification {
        val title = when (s.role) {
            SessionRole.SEND -> getString(R.string.notif_sending)
            SessionRole.RECEIVE -> getString(R.string.notif_receiving)
            SessionRole.PC_SHARE -> getString(R.string.notif_pc_share)
            SessionRole.APP_SHARE -> getString(R.string.notif_app_share)
            null -> getString(R.string.app_name)
        }
        val text = when (s.phase) {
            SessionPhase.WAITING_FOR_PEER -> getString(R.string.notif_waiting)
            SessionPhase.TRANSFERRING -> "${s.completedCount}/${s.items.size} · ${(s.fraction * 100).toInt()}%"
            else -> s.statusMessage ?: getString(R.string.notif_preparing)
        }
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TransferService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(open)
            .addAction(0, getString(R.string.action_stop), stop)
            .apply {
                if (s.phase == SessionPhase.TRANSFERRING && s.totalBytes > 0) setProgress(1000, (s.fraction * 1000).toInt(), false)
                else if (s.phase == SessionPhase.PREPARING || s.phase == SessionPhase.CONNECTING) setProgress(0, 0, true)
            }
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "transfers"
        private const val NOTIFICATION_ID = 42
        private const val MAX_WAKE_MS = 6 * 60 * 60 * 1000L // safety cap; released as soon as the session ends
        private const val ACTION_STOP = "com.dextral.fileshare.STOP"

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException (12+) if somehow started from the background.
                // The session still runs while the app is visible.
                android.util.Log.w("TransferService", "foreground start refused", e)
            }
        }

        const val EXTRA_OPEN_URI = "com.dextral.fileshare.OPEN_URI"
        const val EXTRA_OPEN_MIME = "com.dextral.fileshare.OPEN_MIME"
        const val EXTRA_OPEN_NAME = "com.dextral.fileshare.OPEN_NAME"
        const val EXTRA_SHOW_HISTORY = "com.dextral.fileshare.SHOW_HISTORY"
        private const val DONE_CHANNEL_ID = "transfers_done"
        private const val DONE_NOTIFICATION_ID = 43

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(DONE_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(DONE_CHANNEL_ID, context.getString(R.string.notif_channel_done), NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, context.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
    }
}
