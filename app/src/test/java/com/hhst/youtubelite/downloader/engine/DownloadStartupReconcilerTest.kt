package com.hhst.youtubelite.downloader.engine

import com.hhst.youtubelite.downloader.core.AssetKind
import com.hhst.youtubelite.downloader.core.DownloadPhase
import com.hhst.youtubelite.downloader.core.DownloadStatus
import com.hhst.youtubelite.downloader.core.DownloadTarget
import com.hhst.youtubelite.downloader.core.NoOpFinalizer
import com.hhst.youtubelite.downloader.core.NoOpPublisher
import com.hhst.youtubelite.downloader.core.NoOpResolver
import com.hhst.youtubelite.downloader.core.NoOpTransport
import com.hhst.youtubelite.downloader.core.request
import com.hhst.youtubelite.downloader.io.DownloadDirectories
import com.hhst.youtubelite.downloader.ui.DownloadActions
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStartupReconcilerTest {

    private fun env(sdk: Int): Triple<SchedulerHarness, DownloadStartupReconciler, DownloadDirectories> {
        val harness = SchedulerHarness(sdk)
        val dirs = DownloadDirectories(File(System.getProperty("java.io.tmpdir"), "dl-rec-${System.nanoTime()}"))
        val rec = DownloadStartupReconciler(
            repository = harness.repo,
            coordinator = harness.wired,
            scheduler = harness.scheduler,
            publisher = NoOpPublisher,
            directories = dirs,
        )
        return Triple(harness, rec, dirs)
    }

    @Test
    fun repairsSubmittedButUnscheduled_andMissingSystemJob() = runTest {
        val (harness, rec, _) = env(33)
        val batchId = harness.wired.enqueue(request("a"), "s1").batchId
        val taskId = harness.wired.ownedTaskIds(batchId).single()
        harness.work.states.clear()
        harness.work.enqueued.clear()
        rec.reconcile()
        assertTrue(harness.work.enqueued.any { it.uniqueName == DownloadWorkNames.transfer(batchId) })

        harness.work.states.clear()
        harness.work.enqueued.clear()
        rec.reconcile()
        assertTrue(
            "scheduled-but-missing-system-job should repair",
            harness.work.enqueued.any { it.batchId == batchId } ||
                harness.scheduler.plans.any { it.batchId == batchId && it.kind == DownloadWorkKind.TRANSFER },
        )
    }

    @Test
    fun waitingSystem_forceStop_doesNotAutoResumeAsUser() = runTest {
        val (harness, rec, _) = env(33)
        val id = harness.wired.enqueue(request("a"), "s1").created.single().taskId
        harness.wired.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER)
        harness.work.enqueued.clear()
        harness.work.states.clear()
        rec.reconcile()
        assertEquals(DownloadStatus.WAITING_SYSTEM, harness.repo.transact { getTask(id) }!!.status)
        assertTrue(harness.work.enqueued.none { it.kind == DownloadWorkKind.TRANSFER })
        assertTrue(harness.uidt.registered.isEmpty())
    }

    @Test
    fun lateWorkerCallback_staleGeneration_cannotUnpause() = runTest {
        val harness = SchedulerHarness(33)
        val id = harness.wired.enqueue(request("a"), "s1").created.single().taskId
        harness.wired.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER)
        harness.wired.pause(DownloadTarget.Task(id))
        assertFalse(harness.wired.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER))
        val executor = DownloadBatchExecutor(
            engine = DownloadEngine(
                coordinator = harness.wired,
                repository = harness.repo,
                resolver = NoOpResolver,
                transport = NoOpTransport,
                finalizer = NoOpFinalizer,
                publisher = NoOpPublisher,
                directories = DownloadDirectories(
                    File(System.getProperty("java.io.tmpdir"), "dl-e-${System.nanoTime()}"),
                ),
            ),
            repository = harness.repo,
            coordinator = harness.wired,
            scheduler = harness.scheduler,
        )
        executor.executeTransfer(harness.wired.batchIdForTask(id)!!)
        val snap = harness.repo.transact { snapshot(id) }!!
        assertEquals(DownloadStatus.PAUSED, snap.task.status)
        assertTrue(snap.task.userPaused)
        assertFalse(harness.wired.reportExecution(id, 0, DownloadStatus.QUEUED, DownloadPhase.TRANSFER))
    }

    @Test
    fun notificationPause_reachesCoordinator() = runTest {
        val harness = SchedulerHarness(33)
        val batchId = harness.wired.enqueue(request("a"), "s1").batchId
        val id = harness.wired.ownedTaskIds(batchId).single()
        harness.wired.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER)
        DownloadActions.apply(harness.wired, DownloadActions.PAUSE, batchId)
        val snap = harness.repo.transact { snapshot(id) }!!
        assertTrue(snap.task.userPaused)
        assertEquals(DownloadStatus.PAUSED, snap.task.status)
    }

    @Test
    fun permissionDenied_stillLeavesRoomAccurate() = runTest {
        val harness = SchedulerHarness(33)
        harness.notifications.enabled = false
        val id = harness.wired.enqueue(request("a"), "s1").created.single().taskId
        assertTrue(harness.notifications.posted.isEmpty())
        val snap = harness.repo.transact { snapshot(id) }!!
        assertEquals(DownloadStatus.QUEUED, snap.task.status)
        assertTrue(snap.schedule!!.pending)
        assertTrue(harness.work.enqueued.isNotEmpty())
    }

}

class DownloadNotificationControllerTest {

    @Test
    fun restoredCompletionStaysDismissedAndANewCompletionStillPosts() = runBlocking {
        val port = RecordingNotificationPort()
        val controller = DownloadNotificationController(port)
        val harness = SchedulerHarness(33)
        val restored = harness.wired.enqueue(request("old"), "old")
        harness.wired.reportAssetPublished(restored.created.single().taskId, 0,
            AssetKind.VIDEO, "content://test/old.mp4")
        val old = harness.repo.transact { batchView(restored.batchId) }!!
        controller.restore(old)
        controller.publish(old)
        assertTrue(port.posted.isEmpty())
        val fresh = harness.wired.enqueue(request("new"), "new")
        controller.publish(harness.repo.transact { batchView(fresh.batchId) }!!)
        harness.wired.reportAssetPublished(fresh.created.single().taskId, 0,
            AssetKind.VIDEO, "content://test/new.mp4")
        controller.publish(harness.repo.transact { batchView(fresh.batchId) }!!)
        assertEquals(2, port.posted.size)
        assertTrue(port.posted.last().second.complete)
        controller.publish(old)
        assertEquals(2, port.posted.size)
    }

    @Test
    fun unchangedPayloadIsNotReposted_butPauseFlushesImmediately() {
        val port = RecordingNotificationPort()
        var now = 0L
        val c = DownloadNotificationController(port) { now }
        val harness = SchedulerHarness(33)
        runBlocking {
            val batchId = harness.wired.enqueue(request("a"), "s1").batchId
            val view = harness.repo.transact { batchView(batchId) }!!
            c.publish(view)
            c.publish(view)
            assertEquals(1, port.posted.size)
            now = 1_200L
            c.publish(view)
            assertEquals(1, port.posted.size)
            harness.wired.pause(DownloadTarget.Batch(batchId))
            c.publish(harness.repo.transact { batchView(batchId) }!!)
            assertEquals(2, port.posted.size)
            assertTrue(port.posted.last().second.showResume)
        }
    }

    @Test
    fun permissionDenied_skipsNotify() {
        val port = RecordingNotificationPort(enabled = false)
        val c = DownloadNotificationController(port)
        val harness = SchedulerHarness(33)
        runBlocking {
            val batchId = harness.wired.enqueue(request("a"), "s1").batchId
            val view = harness.repo.transact { batchView(batchId) }!!
            c.publish(view)
            assertTrue(port.posted.isEmpty())
            port.enabled = true
            c.publish(view)
            assertEquals(1, port.posted.size)
        }
    }

    @Test
    fun completedBatchIsNotRepostedWhenOtherDownloadsEmit() = runBlocking {
        val port = RecordingNotificationPort()
        var now = 0L
        val controller = DownloadNotificationController(port) { now }
        val harness = SchedulerHarness(33)
        val result = harness.wired.enqueue(request("a"), "s1")
        harness.wired.reportAssetPublished(result.created.single().taskId, 0,
            AssetKind.VIDEO, "content://test/complete.mp4")
        val view = harness.repo.transact { batchView(result.batchId) }!!
        controller.publish(view)
        repeat(10) { now += 1_200L; controller.publish(view) }
        assertEquals(1, port.posted.size)
        assertTrue(port.posted.single().second.complete)
    }
}
