package io.github.irulune.windroid.setup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.irulune.windroid.WinDroidApplication
import io.github.irulune.windroid.core.deps.SetupState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Keeps the process alive (and shows progress) while runtime components download and install. */
class SetupService : Service() {
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Starting setup", 0L, null))
        val controller = (application as WinDroidApplication).container.setupController
        watcher?.cancel()
        watcher = CoroutineScope(Dispatchers.Default).launch {
            controller.state.collect { state ->
                when (state) {
                    is SetupState.Working -> notificationManager().notify(NOTIFICATION_ID, buildNotification(state.label, state.bytesDone, state.bytesTotal))
                    is SetupState.Planned -> Unit // install() has not published its first step yet
                    is SetupState.Succeeded, is SetupState.Failed, SetupState.Cancelled, SetupState.Idle -> {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        watcher?.cancel()
        super.onDestroy()
    }

    private fun notificationManager(): NotificationManager = getSystemService(NotificationManager::class.java)

    private fun ensureChannel() {
        val manager = notificationManager()
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Runtime setup", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification(text: String, done: Long, total: Long?): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Setting up the Windows runtime")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (total != null && total > 0) {
            builder.setProgress(100, ((done * 100) / total).toInt().coerceIn(0, 100), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            builder.setContentIntent(PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "runtime-setup"
        private const val NOTIFICATION_ID = 4107

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, SetupService::class.java))
        }
    }
}
