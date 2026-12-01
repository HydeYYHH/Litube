package com.hhst.youtubelite.downloader.engine

import com.hhst.youtubelite.content.KeywordFilters
import kotlinx.coroutines.flow.combine
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.hhst.youtubelite.R
import com.hhst.youtubelite.downloader.core.DownloadCoordinator
import com.hhst.youtubelite.downloader.core.DownloadFilter
import com.hhst.youtubelite.downloader.data.DownloadRepository
import com.hhst.youtubelite.downloader.ui.DownloadActionActivity
import com.hhst.youtubelite.downloader.ui.DownloadActionReceiver
import com.hhst.youtubelite.downloader.ui.DownloadActions
import com.hhst.youtubelite.extractor.Promise
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Channel shared by worker foreground notifications and the progress watcher. */
internal const val DOWNLOAD_CHANNEL_ID = "download_channel"

internal fun ensureDownloadChannel(context: Context) {
    if (Build.VERSION.SDK_INT < 26) return
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(DOWNLOAD_CHANNEL_ID) == null) {
        manager.createNotificationChannel(
            NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                context.getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = context.getString(R.string.download_channel_desc) },
        )
    }
}

class AndroidNotificationPort(
    private val context: Context,
) : DownloadNotificationPort {
    override fun notify(id: Int, payload: DownloadNotificationPayload) {
        if (!areNotificationsEnabled()) return
        val manager = NotificationManagerCompat.from(context)
        ensureDownloadChannel(context)
        val builder = NotificationCompat.Builder(context, DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_play)
            .setContentTitle(payload.title)
            .setContentText(payloadText(payload))
            .setOnlyAlertOnce(true)
            .setOngoing(payload.ongoing)
            .setSilent(true)
        if (payload.progress in 0..100) {
            builder.setProgress(100, payload.progress, false)
        }
        builder.setContentIntent(activityIntent(DownloadActions.VIEW, payload.batchId))
        if (payload.showPause) {
            builder.addAction(
                0,
                context.getString(R.string.action_pause),
                broadcastIntent(DownloadActions.PAUSE, payload.batchId),
            )
        }
        if (payload.showResume) {
            builder.addAction(
                0,
                context.getString(R.string.download_resume),
                activityIntent(DownloadActions.RESUME, payload.batchId),
            )
        }
        if (payload.showCancel) {
            builder.addAction(
                0,
                context.getString(R.string.cancel),
                broadcastIntent(DownloadActions.CANCEL, payload.batchId),
            )
        }
        builder.addAction(
            0,
            context.getString(R.string.download_view),
            activityIntent(DownloadActions.VIEW, payload.batchId),
        )
        try {
            manager.notify(id, builder.build())
        } catch (_: SecurityException) {
            // Notification access can change after the enabled check.
        }
    }

    override fun cancel(id: Int) {
        NotificationManagerCompat.from(context).cancel(id)
    }

    override fun areNotificationsEnabled(): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun payloadText(payload: DownloadNotificationPayload): String = when (payload.text) {
        "complete" -> context.getString(R.string.download_complete)
        "paused" -> context.getString(R.string.download_paused)
        "failed" -> context.getString(R.string.download_failed)
        else -> payload.text
    }

    private fun broadcastIntent(action: String, batchId: String): PendingIntent {
        val intent = Intent(context, DownloadActionReceiver::class.java)
            .setAction(action)
            .putExtra(DownloadActions.EXTRA_BATCH_ID, batchId)
        return PendingIntent.getBroadcast(
            context,
            DownloadWorkNames.notificationId(batchId) xor action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun activityIntent(action: String, batchId: String): PendingIntent {
        val intent = DownloadActionActivity.intent(context, action, batchId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            context,
            DownloadWorkNames.notificationId(batchId) xor action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

class DownloadNotificationWatcher(
    private val coordinator: DownloadCoordinator,
    private val repository: DownloadRepository,
    private val controller: DownloadNotificationController,
    private val scope: CoroutineScope = Promise.DEFAULT_SCOPE,
) {
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            var restoring = true
            coordinator.observeDownloads(DownloadFilter()).distinctUntilChanged()
                .combine(KeywordFilters.state) { snaps, _ -> snaps }.collect { snaps ->
                val batchIds = snaps.mapNotNull { it.batchId }.distinct()
                batchIds.forEach { batchId ->
                    val view = repository.transact { batchView(batchId) } ?: return@forEach
                    if (restoring) controller.restore(view)
                    controller.publish(view)
                }
                restoring = false
            }
        }
    }
}
