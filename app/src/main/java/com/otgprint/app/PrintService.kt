package com.otgprint.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** The app's notifications: one that follows a running job, one for how it ended. */
object Notifier {
    private const val RUNNING = "printing"
    private const val RESULTS = "results"
    const val RUNNING_ID = 1
    private const val RESULT_ID = 2

    private fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun channels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        manager(context).createNotificationChannel(NotificationChannel(RUNNING, "Printing now", NotificationManager.IMPORTANCE_LOW))
        manager(context).createNotificationChannel(NotificationChannel(RESULTS, "Print finished or needs you", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun running(context: Context, job: JobState.Running?): Notification {
        val cancel = PendingIntent.getService(
            context, 1, Intent(context, PrintService::class.java).setAction(PrintService.ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val percent = job?.let { (((it.sheet + it.fraction) / it.sheets.coerceAtLeast(1)) * 100).toInt().coerceIn(0, 100) } ?: 0
        return NotificationCompat.Builder(context, RUNNING)
            .setSmallIcon(R.drawable.ic_printer)
            .setContentTitle(if (job?.cancelling == true) "Cancelling…" else "Printing: $percent%")
            .setContentText(job?.notice ?: job?.let { "Sheet ${(it.sheet + 1).coerceAtMost(it.sheets)} of ${it.sheets}. Keep the cable connected." })
            .setStyle(job?.notice?.let { NotificationCompat.BigTextStyle().bigText(it) })
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
            .addAction(0, "Cancel printing", cancel)
            .build()
    }

    /** Tells the user how a job ended, or that the printer wants something. Silently does nothing if notifications are off. */
    fun result(context: Context, title: String, text: String) {
        val n = NotificationCompat.Builder(context, RESULTS)
            .setSmallIcon(R.drawable.ic_printer)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        runCatching { manager(context).notify(RESULT_ID, n) }
    }

    fun clearResult(context: Context) = runCatching { manager(context).cancel(RESULT_ID) }
}

/**
 * Keeps a print job going while the user is in another app. The job itself runs in
 * [PrintController]; this only holds the process and the processor awake and shows progress.
 */
class PrintService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var shown: JobState? = null

    private val tick = object : Runnable {
        override fun run() {
            val job = AppState.job
            if (job is JobState.Running) {
                if (job != shown) {
                    shown = job
                    runCatching { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(Notifier.RUNNING_ID, Notifier.running(this@PrintService, job)) }
                }
                handler.postDelayed(this, 500)
            } else {
                finish(job)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            PrintController.cancel()
            return START_NOT_STICKY
        }
        Notifier.channels(this)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, Notifier.RUNNING_ID, Notifier.running(this, AppState.job as? JobState.Running), type)
        } catch (e: Exception) {
            // Without it the job still runs for as long as the app stays open.
            android.util.Log.w("OtgPrint", "no foreground service: $e")
            stopSelf()
            return START_NOT_STICKY
        }
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "otgprint:job").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L)
            }
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_NOT_STICKY
    }

    private fun finish(job: JobState?) {
        if (!AppState.visible) {
            when (job) {
                is JobState.Finished ->
                    if (AppState.pendingSecond != null) Notifier.result(this, "First side done", "Open PulKom Print to turn the sheets over and print the other side.")
                    else Notifier.result(this, "Sent to printer", job.notice ?: "${job.sheets} ${if (job.sheets == 1) "sheet" else "sheets"} sent. Keep the cable connected until the printer stops.")
                is JobState.Failed -> Notifier.result(this, "Printing failed", job.message)
                JobState.Cancelled -> Notifier.result(this, "Printing cancelled", "Pages already sent to the printer may still come out.")
                else -> {}
            }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL = "com.otgprint.app.CANCEL_PRINT"

        fun start(context: Context) {
            try {
                val intent = Intent(context, PrintService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            } catch (e: Exception) {
                android.util.Log.w("OtgPrint", "service not started: $e")
            }
        }
    }
}
