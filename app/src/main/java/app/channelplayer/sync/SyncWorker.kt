package app.channelplayer.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.channelplayer.R
import app.channelplayer.container
import app.channelplayer.data.Prefs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.TimeUnit

/** Runs folder sync in the background, also when the app is closed. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val c = (applicationContext as android.app.Application).container
        if (!c.prefs.syncEnabled && c.prefs.phoneCopies.value.isEmpty() && !inputData.getBoolean(KEY_MANUAL, false)) return Result.success()
        if (c.prefs.syncPaused) return Result.success()
        // Show a notification while syncing, so Android lets a long upload or download finish.
        try {
            setForeground(foregroundInfo("Starting…"))
        } catch (_: Exception) {
            // Not allowed right now (some phones block it); sync still runs for a while and resumes next time.
        }
        val ok = coroutineScope {
            val updates = launch {
                c.sync.status.collectLatest { s ->
                    if (s.running) try { setForeground(foregroundInfo(s.message)) } catch (_: Exception) {}
                }
            }
            val r = c.sync.run(manual = inputData.getBoolean(KEY_MANUAL, false))
            updates.cancel()
            r
        }
        if (ok) c.playlists.refreshQuietly()
        return if (ok) Result.success() else Result.retry()
    }

    private fun foregroundInfo(text: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Folder sync", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Syncing music folder")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .addAction(
                0, "Pause",
                android.app.PendingIntent.getBroadcast(
                    applicationContext, 1,
                    android.content.Intent(applicationContext, SyncPauseReceiver::class.java),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
    }

    companion object {
        private const val CHANNEL = "folder_sync"
        private const val NOTIFICATION_ID = 4711
        private const val KEY_MANUAL = "manual"
        private const val PERIODIC = "folder-sync"
        private const val NOW = "folder-sync-now"

        private fun constraints(prefs: Prefs) = Constraints.Builder()
            .setRequiredNetworkType(if (prefs.syncWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        /** Starts or stops the hourly background sync to match the settings. */
        fun schedule(context: Context, prefs: Prefs) {
            val wm = WorkManager.getInstance(context)
            if (!prefs.syncEnabled && prefs.phoneCopies.value.isEmpty()) {
                wm.cancelUniqueWork(PERIODIC)
                return
            }
            val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(constraints(prefs))
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        /** Runs a sync as soon as the network rules allow. */
        fun syncNow(context: Context, prefs: Prefs) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints(prefs))
                .setInputData(androidx.work.workDataOf(KEY_MANUAL to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
        }
    }
}

/** The Pause button in the sync notification. Files being copied right now finish first. */
class SyncPauseReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) {
        (context.applicationContext as android.app.Application).container.sync.pause()
    }
}
