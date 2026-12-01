package com.hhst.youtubelite.downloader.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadGenerationTest {

    @Test
    fun staleGeneration_runningCallbackIgnored() = runTest {
        val harness = DownloadHarness()
        val id = harness.coordinator.enqueue(request("a"), "s1").created.single().taskId
        harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER)
        harness.coordinator.pause(DownloadTarget.Task(id))
        val genAfterPause = harness.repo.transact { getTask(id) }!!.executionGeneration
        assertTrue(genAfterPause > 0)
        assertFalse(
            harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER),
        )
        val snap = harness.repo.transact { snapshot(id) }!!
        assertEquals(DownloadStatus.PAUSED, snap.task.status)
        assertTrue(snap.task.userPaused)
        assertEquals(DownloadPhase.TRANSFER, snap.task.phase)
    }

    @Test
    fun staleGeneration_chunkAndPublishIgnored() = runTest {
        val harness = DownloadHarness()
        val id = harness.coordinator.enqueue(request("a"), "s1").created.single().taskId
        harness.coordinator.pause(DownloadTarget.Task(id))
        val componentId = harness.repo.transact { snapshot(id) }!!.assets.single().components.first().component.id
        assertFalse(
            harness.coordinator.reportChunk(
                id,
                0,
                DownloadChunk("late", componentId, 0, 1, 2, verified = true),
            ),
        )
        assertFalse(harness.coordinator.reportAssetPublished(id, 0, AssetKind.VIDEO, "file://late.mp4"))
        val snap = harness.repo.transact { snapshot(id) }!!
        assertTrue(snap.assets.single().components.first().chunks.isEmpty())
        assertFalse(snap.assets.single().asset.published)
        assertEquals(CompletionKind.NONE, snap.task.completion)
    }

    @Test
    fun currentGeneration_isApplied() = runTest {
        val harness = DownloadHarness()
        val id = harness.coordinator.enqueue(request("a"), "s1").created.single().taskId
        assertTrue(harness.coordinator.reportExecution(id, 0, DownloadStatus.RUNNING, DownloadPhase.TRANSFER))
        assertEquals(DownloadStatus.RUNNING, harness.repo.transact { getTask(id) }!!.status)
    }
}
