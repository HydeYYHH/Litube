package com.hhst.youtubelite.downloader.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import com.hhst.youtubelite.downloader.core.BatchSnapshot
import com.hhst.youtubelite.downloader.core.DownloadSnapshotGuard
import com.hhst.youtubelite.downloader.core.SnapshotReject
import com.hhst.youtubelite.ui.NativeActivity
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Call-site API: queue toolbar, player overflow, web injection, extension nav and system share open
 * confirm sheets or the manager through these methods — never Worker, Service, or DAO.
 */
object DownloadUi {
    const val EXTRA_BATCH_ID = DownloadActions.EXTRA_BATCH_ID
    const val EXTRA_VIDEO_ID = "videoId"
    const val EXTRA_TITLE = "title"
    const val EXTRA_AUTHOR = "author"
    const val EXTRA_THUMBNAIL = "thumbnailUrl"
    const val EXTRA_SNAPSHOT_ID = "snapshotId"
    const val EXTRA_PREFER_AUDIO = "preferAudio"

    fun showSingleConfirm(
        context: Context,
        videoId: String,
        title: String = "",
        author: String? = null,
        thumbnailUrl: String? = null,
        preferAudio: Boolean = false,
    ) {
        launchConfirm(context, DownloadSheetActivity.singleIntent(context, videoId, title, author, thumbnailUrl, preferAudio))
    }

    fun showBatchConfirm(context: Context, snapshot: BatchSnapshot): DownloadUiStart {
        val reject = DownloadSnapshotGuard.validate(snapshot)
        if (reject != null) return DownloadUiStart.Rejected(reject)
        val id = DownloadUiSessions.put(context, snapshot)
        launchConfirm(context, DownloadSheetActivity.batchIntent(context, id))
        return DownloadUiStart.Started
    }

    fun openManager(context: Context, batchId: String? = null) {
        context.startActivity(
            DownloadActivity.intent(context, batchId = batchId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    private fun launchConfirm(context: Context, intent: Intent) {
        var host = context
        while (host is ContextWrapper) {
            if (host is NativeActivity) {
                host.launchDownloadConfirmation(intent)
                return
            }
            host = host.baseContext
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

sealed class DownloadUiStart {
    data object Started : DownloadUiStart()
    data class Rejected(val reason: SnapshotReject) : DownloadUiStart()
}

internal object DownloadUiSessions {
    private val memory = ConcurrentHashMap<String, BatchSnapshot>()
    private val json = Json { ignoreUnknownKeys = true }

    fun put(context: Context, snapshot: BatchSnapshot): String {
        val id = UUID.randomUUID().toString()
        memory[id] = snapshot
        runCatching {
            file(context, id).writeText(json.encodeToString(BatchSnapshot.serializer(), snapshot))
        }
        return id
    }

    fun get(context: Context, id: String): BatchSnapshot? {
        memory[id]?.let { return it }
        val stored = file(context, id)
        if (!stored.exists()) return null
        return runCatching {
            json.decodeFromString(BatchSnapshot.serializer(), stored.readText())
        }.getOrNull()?.also { memory[id] = it }
    }

    private fun file(context: Context, id: String) =
        File(context.cacheDir, "download-snapshot-$id.json")
}
