package com.hhst.youtubelite.downloader.engine

import com.hhst.youtubelite.downloader.core.*
import com.hhst.youtubelite.downloader.data.*
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.After

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadNotificationWatcherTest {
    @After fun clearKeywordRules() { KeywordFilters.update(KeywordFilterRules()) }

    @Test fun aRuleChangeCancelsAlreadyPostedTitlesAndDisablingItRestoresWithoutTouchingDownloads() = runTest {
        val harness = SchedulerHarness(33)
        val result = harness.wired.enqueue(request("hidden", "Muted title"), "existing")
        val port = RecordingNotificationPort()
        val watcher = DownloadNotificationWatcher(harness.wired, harness.repo, DownloadNotificationController(port), backgroundScope)
        watcher.start()
        runCurrent()
        assertEquals(1, port.posted.size)
        KeywordFilters.update(KeywordFilterRules(true, listOf("muted")))
        runCurrent()
        assertTrue(port.cancelled.contains(DownloadWorkNames.notificationId(result.batchId)))
        assertEquals(1, port.posted.size)
        KeywordFilters.update(KeywordFilterRules())
        runCurrent()
        assertEquals(2, port.posted.size)
        assertEquals(result.batchId, port.posted.last().second.batchId)
    }
    @Test fun manyTasksUseOneViewReadPerBatchWithoutTaskToBatchLookups() = runTest {
        val harness = SchedulerHarness(33)
        val inputs = (0 until 40).map { request("v$it") }
        val batch = harness.wired.enqueueBatch(BatchSnapshot(BatchSource.PLAYLIST, "Playlist", inputs),
            BatchSelection(inputs.indices.toSet()), "playlist")
        val other = harness.wired.enqueue(request("other"), "other")
        var taskLookups = 0
        val snapshots = MutableStateFlow(harness.repo.transact { downloads(DownloadFilter()) })
        val batchReads = mutableListOf<String>()
        val counted = object : DownloadRepository by harness.repo {
            override fun observeDownloads(filter: DownloadFilter) = snapshots

            override suspend fun <T> transact(block: suspend DownloadSession.() -> T): T = harness.repo.transact {
                val actual = this
                block(object : DownloadSession by actual {
                    override suspend fun itemsForTask(taskId: String): List<DownloadItem> {
                        taskLookups++
                        return actual.itemsForTask(taskId)
                    }
                    override suspend fun batchView(batchId: String): BatchView? {
                        batchReads += batchId
                        return actual.batchView(batchId)
                    }
                })
            }
        }
        val coordinator = DownloadCoordinator(counted)
        val port = RecordingNotificationPort()
        val watcher = DownloadNotificationWatcher(coordinator, counted, DownloadNotificationController(port), backgroundScope)
        watcher.start()
        watcher.start()
        runCurrent()
        assertEquals(0, taskLookups)
        assertEquals(setOf(batch.batchId, other.batchId), batchReads.toSet())
        assertEquals(2, batchReads.size)
        assertEquals(2, port.posted.size)
        batchReads.clear()
        harness.wired.pause(DownloadTarget.Batch(batch.batchId))
        snapshots.value = harness.repo.transact { downloads(DownloadFilter()) }
        runCurrent()
        assertEquals(0, taskLookups)
        assertEquals(2, batchReads.size)
        assertEquals(1, batchReads.count { it == batch.batchId })
        assertEquals(1, batchReads.count { it == other.batchId })
        assertTrue(port.posted.last { it.second.batchId == batch.batchId }.second.showResume)
        batchReads.clear()
        snapshots.value = harness.repo.transact { downloads(DownloadFilter()) }
        runCurrent()
        assertTrue(batchReads.isEmpty())
    }
}
