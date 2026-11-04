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

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        startInForeground(buildNotification(SessionState(phase = SessionPhase.PREPARING)))
        val manager = (application as FileShareApp).container.sessionManager
        lifecycleScope.launch {
            manager.state.collectLatest { s ->
                if (!s.phase.isActive) {
                    ServiceCompat.stopForeground(this@TransferService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(s))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            (application as FileShareApp).container.sessionManager.stop()
        }
        return START_NOT_STICKY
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
        private const val ACTION_STOP = "com.dextral.fileshare.STOP"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, context.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
    }
}
