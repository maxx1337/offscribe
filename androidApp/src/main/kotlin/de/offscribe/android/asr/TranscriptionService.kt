package de.offscribe.android.asr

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
 * Keeps the process alive while [TranscriptionJob] runs, with a notification showing the progress and a
 * cancel button (E-010). The work itself lives in [TranscriptionJob]; this service only watches it.
 * A partial wake lock keeps the CPU running when the screen is off.
 */
class TranscriptionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            TranscriptionJob.cancel()
            if (!started) stopSelf() // the job reports the end; nothing to watch without it
            return START_NOT_STICKY
        }
        if (started) return START_NOT_STICKY
        started = true
        createChannel(this)
        val type = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, progressNotification(TranscriptionJob.state.value), type)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Offscribe:Transkription")
            .apply { acquire(MAX_WAKE_LOCK_MS) }

        scope.launch {
            // Update at most once per percent; the job reports far more often.
            TranscriptionJob.state
                .map { s -> s?.let { Triple(it.running, (it.fraction?.times(100))?.toInt(), it.stage.substringBefore(" (")) } to s }
                .distinctUntilChanged { a, b -> a.first == b.first }
                .collect { (_, s) ->
                    val manager = getSystemService(NotificationManager::class.java)
                    if (s == null || !s.running) {
                        ServiceCompat.stopForeground(this@TranscriptionService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        if (s != null) manager.notify(DONE_NOTIFICATION_ID, doneNotification(s))
                        stopSelf()
                    } else {
                        manager.notify(NOTIFICATION_ID, progressNotification(s))
                    }
                }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    /** Android 15 ends mediaProcessing/dataSync services after 6 h; the job would be cancelled then. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        TranscriptionJob.cancel()
        stopSelf()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun progressNotification(s: TranscriptionJobState?): Notification {
        val cancel = PendingIntent.getService(
            this, 1,
            Intent(this, TranscriptionService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val percent = s?.fraction?.let { (it * 100).toInt() }
        // Only the file name and the progress: never transcript text on the lock screen.
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Transkribiere ${s?.fileName ?: ""}")
            .setContentText(s?.stage?.substringBefore(" (") ?: "")
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, "Abbrechen", cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun doneNotification(s: TranscriptionJobState): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(if (s.error == null) "Transkription fertig" else "Transkription beendet")
            .setContentText(s.error ?: s.fileName)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()

    companion object {
        private const val CHANNEL_ID = "transcription"
        private const val NOTIFICATION_ID = 1
        private const val DONE_NOTIFICATION_ID = 2
        private const val ACTION_CANCEL = "de.offscribe.android.CANCEL_TRANSCRIPTION"
        private const val MAX_WAKE_LOCK_MS = 6 * 60 * 60 * 1000L

        /** Call right after [TranscriptionJob.start], from the foreground (an activity). */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TranscriptionService::class.java))
        }

        private fun createChannel(context: Context) {
            val channel = NotificationChannel(CHANNEL_ID, "Transkription", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Fortschritt laufender Transkriptionen"
            }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
