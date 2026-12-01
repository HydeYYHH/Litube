package com.hhst.youtubelite.downloader.ui

import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.content.KeywordFilteredContentException
import com.hhst.youtubelite.downloader.core.BatchSelection
import com.hhst.youtubelite.downloader.core.BatchSnapshot
import com.hhst.youtubelite.downloader.core.BatchSource
import com.hhst.youtubelite.downloader.core.AssetKind
import com.hhst.youtubelite.downloader.core.DownloadChunk
import com.hhst.youtubelite.downloader.core.DownloadConfig
import com.hhst.youtubelite.downloader.core.DownloadFilter
import com.hhst.youtubelite.downloader.core.DownloadHarness
import com.hhst.youtubelite.downloader.core.DownloadPrefs
import com.hhst.youtubelite.downloader.core.DownloadTarget
import com.hhst.youtubelite.downloader.core.InputComponentKind
import com.hhst.youtubelite.downloader.core.RemoveMode
import com.hhst.youtubelite.downloader.core.ResolvedComponentUpdate
import com.hhst.youtubelite.downloader.core.request
import com.hhst.youtubelite.downloader.core.fixtureVideoId
import com.hhst.youtubelite.downloader.net.DownloadHttpClients
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadViewModelTest {
    @After fun clearKeywordRules() { KeywordFilters.update(KeywordFilterRules()) }

    @Test fun filtersExistingDownloadsWithoutDeletingThemAndBlocksStaleConfirmations() = runTest {
        val harness = DownloadHarness()
        val hidden = request("hidden", "Muted title")
        val visible = request("visible", "Visible title")
        val batch = harness.coordinator.enqueueBatch(BatchSnapshot(BatchSource.PLAYLIST, "Playlist", listOf(hidden, visible)),
            BatchSelection(setOf(0, 1)), "existing")
        val vm = DownloadViewModel(harness.coordinator)
        KeywordFilters.update(KeywordFilterRules(true, listOf("muted")))
        assertEquals(listOf(visible.videoId), vm.observeDownloads().first().map { it.videoId })
        assertEquals(listOf(visible.videoId), vm.observeBatch(batch.batchId).first()!!.items.map { it.videoId })
        assertTrue(vm.observeVideo(hidden.videoId).first().tasks.isEmpty())
        try {
            vm.confirmSingle(hidden)
            throw AssertionError("A hidden stale selection must not enqueue")
        } catch (expected: KeywordFilteredContentException) { assertEquals("keyword_filtered", expected.message) }
        assertEquals(2, harness.coordinator.observeDownloads().first().size)
        KeywordFilters.update(KeywordFilterRules())
        assertEquals(setOf(hidden.videoId, visible.videoId), vm.observeDownloads().first().map { it.videoId }.toSet())
        assertEquals(2, vm.observeBatch(batch.batchId).first()!!.items.size)
    }

    @Test fun batchFilteringPreservesOriginalSelectionIndexesAndRejectsABlockedBatchName() = runTest {
        val harness = DownloadHarness()
        val vm = DownloadViewModel(harness.coordinator)
        val snapshot = BatchSnapshot(BatchSource.PLAYLIST, "Playlist",
            listOf(request("hidden", "Muted title"), request("visible", "Visible title")))
        KeywordFilters.update(KeywordFilterRules(true, listOf("muted")))
        vm.confirmBatch(snapshot, BatchSelection(setOf(0, 1)), persistPrefs = false)
        assertEquals(listOf(snapshot.items[1].videoId), harness.coordinator.observeDownloads().first().map { it.task.videoId })
        try {
            vm.confirmBatch(snapshot.copy(name = "Muted playlist"), BatchSelection(setOf(1)), persistPrefs = false)
            throw AssertionError("A hidden batch title must not enqueue")
        } catch (_: KeywordFilteredContentException) { }
        assertEquals(1, harness.coordinator.observeDownloads().first().size)
    }

    @Test
    fun connectionSettingUpdatesBothTheSavedAndLivePerHostBudget() {
        var saved = 0
        val prefs = object : DownloadPrefs {
            override fun setMaxConnections(value: Int) { saved = value }
        }
        val client = DownloadHttpClients.create(maxRequests = 12)
        assertEquals(12, client.dispatcher.maxRequests)
        assertEquals(12, client.dispatcher.maxRequestsPerHost)
        val vm = DownloadViewModel(DownloadHarness().coordinator, prefs = prefs, downloadHttp = client)
        vm.setMaxConnections(7)
        assertEquals(7, saved)
        assertEquals(7, client.dispatcher.maxRequests)
        assertEquals(7, client.dispatcher.maxRequestsPerHost)
    }

    @Test
    fun observeApis_mapPersistedState() = runTest {
        val harness = DownloadHarness()
        val vm = DownloadViewModel(harness.coordinator)
        val result = vm.enqueue(
            request("a", config = DownloadConfig(includeSubtitle = true)),
            "s1",
        )
        val taskId = result.created.single().taskId

        val listed = vm.observeDownloads().first()
        assertEquals(1, listed.size)
        assertEquals(taskId, listed.single().taskId)
        assertFalse(listed.single().fullyDownloaded)

        harness.coordinator.reportAssetPublished(taskId, 0, AssetKind.VIDEO, "file://a.mp4")
        val video = vm.observeVideo(fixtureVideoId("a")).first()
        assertFalse(video.watchPageDownloaded)

        harness.coordinator.reportAssetFailed(taskId, 0, AssetKind.SUBTITLE, "no")
        val partial = vm.observeVideo(fixtureVideoId("a")).first()
        assertFalse(partial.watchPageDownloaded)
        assertEquals(listOf(AssetKind.SUBTITLE), partial.tasks.single().failedKinds)

        harness.coordinator.retryFailed(DownloadTarget.Task(taskId))
        val gen = harness.repo.transact { getTask(taskId) }!!.executionGeneration
        harness.coordinator.reportAssetPublished(taskId, gen, AssetKind.SUBTITLE, "file://a.en.srt")
        val done = vm.observeVideo(fixtureVideoId("a")).first()
        assertTrue(done.watchPageDownloaded)
        assertTrue(done.tasks.single().fullyDownloaded)

        val batch = vm.observeBatch(result.batchId).first()!!
        assertEquals(1, batch.stats.completed)
        assertEquals(taskId, batch.items.single().taskId)
    }

    @Test
    fun observeDownloads_hidesRemoved() = runTest {
        val harness = DownloadHarness()
        val vm = DownloadViewModel(harness.coordinator)
        val id = vm.enqueue(request("a"), "s1").created.single().taskId
        vm.remove(DownloadTarget.Task(id), RemoveMode.RECORD_ONLY).join()
        assertTrue(vm.observeDownloads().first().isEmpty())
        assertEquals(
            1,
            vm.observeDownloads(DownloadFilter(includeRemoved = true)).first().size,
        )
    }

    @Test
    fun progress_ignoresUnusedMuxedInputAndUnknownSidecars() = runTest {
        val harness = DownloadHarness()
        val vm = DownloadViewModel(harness.coordinator)
        val id = vm.enqueue(request("a", config = DownloadConfig(includeCover = true)), "s1").created.single().taskId
        harness.coordinator.reportResolved(id, 0, listOf(ResolvedComponentUpdate(
            AssetKind.VIDEO, InputComponentKind.VIDEO, mimeType = "video/mp4", expectedBytes = 1024)))
        val component = harness.repo.transact { snapshot(id) }!!.assets.first { it.asset.kind == AssetKind.VIDEO }
            .components.first { it.component.kind == InputComponentKind.VIDEO }.component
        val chunk = DownloadChunk("${component.id}:0", component.id, 0, 511, 512, false)
        harness.coordinator.reportChunk(id, 0, chunk)
        val progress = vm.observeDownloads().first().single()
        assertEquals(512L, progress.progressBytes)
        assertEquals(1024L, progress.expectedBytes)
        assertEquals(0.5f, DownloadPresentation.progressFraction(progress.progressBytes, progress.expectedBytes)!!, 0f)

        // A full fetch discards old ranges and promotes the server's trusted length without double-counting live bytes.
        harness.coordinator.reportChunk(id, 0, chunk.copy(receivedBytes = 0, endByte = 0), 2048)
        harness.coordinator.reportChunk(id, 0, chunk.copy(receivedBytes = 256, endByte = 255), 2048)
        val restarted = vm.observeDownloads().first().single()
        assertEquals(256L, restarted.progressBytes)
        assertEquals(2048L, restarted.expectedBytes)
    }

    @Test
    fun failedAsset_exposesReasonEvenWhenVideoWasPublished() = runTest {
        val harness = DownloadHarness()
        val vm = DownloadViewModel(harness.coordinator)
        val id = vm.enqueue(request("a", config = DownloadConfig(includeSubtitle = true)), "s1").created.single().taskId
        harness.coordinator.reportAssetPublished(id, 0, AssetKind.VIDEO, "file://a.mp4")
        harness.coordinator.reportAssetFailed(id, 0, AssetKind.SUBTITLE, "http-404")
        val item = vm.observeDownloads().first().single()
        assertEquals("http-404", DownloadPresentation.failureReason(item))
        vm.retryFailed(DownloadTarget.Task(id)).join()
        assertEquals(null, DownloadPresentation.failureReason(vm.observeDownloads().first().single()))
    }
}
