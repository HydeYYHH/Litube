package com.hhst.youtubelite.downloader.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPauseCancelRaceTest {

    @Test
    fun userPause_notOverriddenByLateRunningOrWaitingNetwork() = runTest {
        val harness = DownloadHarness()
        val id = harness.coordinator.enqueue(request("a"), "s1").created.single().taskId
        harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER)
        harness.coordinator.pause(DownloadTarget.Task(id))

        assertFalse(harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER))
        assertFalse(
            harness.coordinator.reportExecution(id, 0, DownloadStatus.WAITING_NETWORK, DownloadPhase.TRANSFER),
        )
        harness.coordinator.onNetworkRestored()
        harness.coordinator.onProcessRestore()

        val snap = harness.repo.transact { snapshot(id) }!!
        assertEquals(DownloadStatus.PAUSED, snap.task.status)
        assertTrue(snap.task.userPaused)
        assertFalse(snap.schedule!!.pending)
    }

    @Test
    fun userCancel_notOverriddenByLateCallbacksOrRestore() = runTest {
        val harness = DownloadHarness()
        val id = harness.coordinator.enqueue(request("a"), "s1").created.single().taskId
        harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER)
        val componentId = harness.repo.transact { snapshot(id) }!!.assets.single().components.first().component.id
        harness.coordinator.reportChunk(
            id,
            0,
            DownloadChunk("tmp", componentId, 0, 10, 11, verified = true, tempPath = "part.tmp"),
        )
        harness.coordinator.cancel(DownloadTarget.Task(id))

        assertFalse(harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER))
        assertFalse(
            harness.coordinator.reportExecution(id, 0, DownloadStatus.WAITING_NETWORK, DownloadPhase.TRANSFER),
        )
        harness.coordinator.onNetworkRestored()
        harness.coordinator.onProcessRestore()

        val snap = harness.repo.transact { snapshot(id) }!!
        assertEquals(DownloadStatus.CANCELLED, snap.task.status)
        assertTrue(snap.task.userCancelled)
        assertTrue(snap.assets.single().components.first().chunks.isEmpty())
        assertEquals(PublishPhase.DELETE_INTENT, snap.assets.single().publish!!.phase)
        assertEquals(listOf(id), harness.transport.cancelled)
    }

    @Test
    fun cancel_keepsSuccessfullyPublishedFiles() = runTest {
        val harness = DownloadHarness()
        val id = harness.coordinator.enqueue(
            request("a", config = DownloadConfig(includeSubtitle = true)),
            "s1",
        ).created.single().taskId
        harness.coordinator.reportAssetPublished(id, 0, AssetKind.VIDEO, "file://a.mp4")
        harness.coordinator.cancel(DownloadTarget.Task(id))
        val snap = harness.repo.transact { snapshot(id) }!!
        val video = snap.assets.first { it.asset.kind == AssetKind.VIDEO }
        val sub = snap.assets.first { it.asset.kind == AssetKind.SUBTITLE }
        assertTrue(video.asset.published)
        assertEquals("file://a.mp4", video.asset.publishedUri)
        assertEquals(PublishPhase.PUBLISHED, video.publish!!.phase)
        assertTrue(video.publish!!.keepOnCancel)
        assertEquals(PublishPhase.DELETE_INTENT, sub.publish!!.phase)
        assertEquals(DownloadStatus.CANCELLED, snap.task.status)
    }

    @Test
    fun processRestore_movesRunningToWaitingSystem_butRespectsPause() = runTest {
        val harness = DownloadHarness()
        val running = harness.coordinator.enqueue(request("a"), "s1").created.single().taskId
        val paused = harness.coordinator.enqueue(request("b"), "s2").created.single().taskId
        harness.coordinator.reportExecution(running, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER)
        harness.coordinator.reportExecution(paused, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER)
        harness.coordinator.pause(DownloadTarget.Task(paused))
        harness.coordinator.onProcessRestore()
        assertEquals(DownloadStatus.WAITING_SYSTEM, harness.repo.transact { getTask(running) }!!.status)
        assertEquals(DownloadStatus.PAUSED, harness.repo.transact { getTask(paused) }!!.status)
    }

    @Test
    fun failedTaskRejectsLateSystemProgressUntilExplicitRetry() = runTest {
        val harness = DownloadHarness()
        val id = harness.coordinator.enqueue(request("a"), "s1").created.single().taskId
        harness.coordinator.reportAssetFailed(id, 0, AssetKind.VIDEO, "ENOMEM")
        assertFalse(harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER))
        assertFalse(harness.coordinator.reportExecution(id, 0, DownloadStatus.WAITING_SYSTEM))
        harness.coordinator.onProcessRestore()
        val failed = harness.repo.transact { snapshot(id) }!!
        assertEquals(DownloadStatus.FAILED, failed.task.status)
        assertEquals(DownloadPhase.COMPLETE, failed.task.phase)
        assertEquals("ENOMEM", failed.assets.single().asset.errorMessage)

        harness.coordinator.retryFailed(DownloadTarget.Task(id))
        val retry = harness.repo.transact { getTask(id) }!!
        assertEquals(DownloadStatus.QUEUED, retry.status)
        assertFalse(harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING))
        assertTrue(harness.coordinator.reportExecution(id, retry.executionGeneration, DownloadStatus.RUNNING))
    }

    @Test
    fun processRestoreRepairsFailedAssetsShownAsDownloadingByOldJobs() = runTest {
        val harness = DownloadHarness()
        val id = harness.coordinator.enqueue(request("a"), "s1").created.single().taskId
        harness.coordinator.reportAssetFailed(id, 0, AssetKind.VIDEO, "ENOMEM")
        harness.repo.transact {
            updateTask(getTask(id)!!.copy(status = DownloadStatus.WAITING_SYSTEM, phase = DownloadPhase.TRANSFER))
        }
        harness.coordinator.onProcessRestore()
        val restored = harness.repo.transact { snapshot(id) }!!
        assertEquals(DownloadStatus.FAILED, restored.task.status)
        assertEquals(DownloadPhase.COMPLETE, restored.task.phase)
        assertEquals("ENOMEM", restored.assets.single().asset.errorMessage)
    }
}
