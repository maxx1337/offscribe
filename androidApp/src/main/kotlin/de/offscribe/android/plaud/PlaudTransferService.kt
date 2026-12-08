package de.offscribe.android.plaud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.offscribe.android.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while [PlaudController] downloads from the recorder, so a long Bluetooth transfer
 * continues with the screen off or the app in the background (type `connectedDevice`). Shows only the
 * progress, with a cancel button; the work itself lives in [PlaudController].
 */
class PlaudTransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = PlaudController.current()
        if (intent?.action == ACTION_CANCEL) {
            controller?.cancel()
            if (!started) stopSelf()
            return START_NOT_STICKY
        }
        if (started) return START_NOT_STICKY
        started = true
        createChannel(this)
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(controller?.state?.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (controller == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch {
            controller.state
                .map { it.busy to it.progress?.let { p -> (p * 100).toInt() } }
                .distinctUntilChanged()
                .collect { (busy, _) ->
                    if (busy == null) {
                        ServiceCompat.stopForeground(this@PlaudTransferService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(controller.state.value))
                    }
                }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(state: PlaudState?): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, PlaudTransferService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val percent = state?.progress?.let { (it * 100).toInt() }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Plaud-Rekorder")
            .setContentText(state?.busy ?: "Lade …")
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Abbrechen", cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "plaud-transfer"
        private const val NOTIFICATION_ID = 11
        private const val ACTION_CANCEL = "de.offscribe.android.CANCEL_PLAUD_TRANSFER"

        /** Call from the visible app when a download starts. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, PlaudTransferService::class.java))
        }

        private fun createChannel(context: Context) {
            val channel = NotificationChannel(CHANNEL_ID, "Plaud-Übertragung", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Fortschritt beim Laden vom Plaud-Rekorder"
            }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
