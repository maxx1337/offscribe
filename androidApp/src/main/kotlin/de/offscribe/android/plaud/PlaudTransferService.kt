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
import android.os.PowerManager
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
 *
 * With automatic transfer (E-025) it also runs while the app stays connected to the recorder or waits for the next
 * attempt ([PlaudState.keepsService]), so the recorder's "recording ended" reaches the app; the button then pauses
 * automatic transfer ("Trennen").
 */
class PlaudTransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collector: kotlinx.coroutines.Job? = null
    private var lastStartId = 0
    /** A foreground service keeps the process, not the CPU: without this the transfer stalls with the screen off. */
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = PlaudController.current()
        if (intent?.action == ACTION_CANCEL) {
            if (controller?.state?.value?.busy == null && controller?.state?.value?.autoSync != null) controller.disconnect() else controller?.cancel()
            if (collector == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        lastStartId = startId
        // Every start must call startForeground, also one that arrives while a stop is pending.
        createChannel(this)
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(controller?.state?.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (controller == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        acquireWakeLock()
        if (collector?.isActive == true) return START_NOT_STICKY
        collector = scope.launch {
            controller.state
                .map { Triple(it.busy, it.progress?.let { p -> (p * 100).toInt() }, it.keepsService to it.autoStatus) }
                .distinctUntilChanged()
                .collect { (busy, _, keep) ->
                    if (busy == null) releaseWakeLock()
                    if (!keep.first) {
                        releaseWakeLock()
                        ServiceCompat.stopForeground(this@PlaudTransferService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        // Ignored if a newer start arrived in the meantime.
                        stopSelf(lastStartId)
                    } else {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(controller.state.value))
                    }
                }
        }
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "offscribe:plaud-transfer")
            .apply { acquire(WAKE_LOCK_TIMEOUT_MS) }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(state: PlaudState?): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, PlaudTransferService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_PLAUD, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val percent = state?.progress?.let { (it * 100).toInt() }
        // Idle with automatic transfer: no progress bar, the button pauses it.
        val idleAuto = state != null && state.busy == null && state.autoSync != null
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(if (idleAuto) android.R.drawable.stat_sys_data_bluetooth else android.R.drawable.stat_sys_download)
            .setContentTitle(if (idleAuto) "Plaud-Rekorder: automatisch übertragen" else "Plaud-Rekorder")
            .setContentText(if (idleAuto) state?.autoStatus ?: "Wartet auf den Rekorder …" else state?.busy ?: "Lade …")
            .apply { if (!idleAuto) setProgress(100, percent ?: 0, percent == null) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, if (idleAuto) "Pausieren" else "Abbrechen", cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "plaud-transfer"
        private const val NOTIFICATION_ID = 11
        /** Upper bound for one download run (a full 64 GB recorder at ~30 kB/s would take longer, but resumes). */
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60 * 60 * 1000L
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
