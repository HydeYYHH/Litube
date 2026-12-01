package com.hhst.youtubelite.player.engine

import com.hhst.youtubelite.extractor.ChapterList
import com.hhst.youtubelite.extractor.Extraction
import com.hhst.youtubelite.extractor.Metadata
import com.hhst.youtubelite.extractor.Promise
import com.hhst.youtubelite.extractor.Stream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSourcePreparationTest {
    @Test fun sourceConstructionDoesNotWaitForAnotherPlayerThreadTurnBetweenSettledPromises() {
        val player = TestCoroutineScheduler()
        val worker = TestCoroutineScheduler()
        val playerScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(player))
        val workerDispatcher = StandardTestDispatcher(worker)
        val workerScope = CoroutineScope(SupervisorJob() + workerDispatcher)
        val extraction = extraction(workerScope)
        var constructions = 0
        try {
            val result = playerScope.async {
                preparePlaybackSource(extraction, { true }, workerDispatcher) { stream, metadata, streamMs, metadataMs ->
                    assertTrue(extraction.stream.done)
                    assertTrue(extraction.metadata.done)
                    assertTrue(streamMs >= 0 && metadataMs >= 0)
                    assertEquals("video", metadata.id)
                    assertTrue(stream === extraction.stream.value)
                    constructions++
                    "source"
                }
            }
            player.runCurrent()
            // The player thread remains occupied until its scheduler is explicitly advanced again.
            worker.runCurrent()
            assertEquals(1, constructions)
            assertFalse(result.isCompleted)
            assertFalse(extraction.chapters.done)
            player.runCurrent()
            assertTrue(result.isCompleted && !result.isCancelled)
        } finally {
            playerScope.cancel()
            workerScope.cancel()
        }
    }

    @Test fun anIdentityChangeAfterMetadataSettlementPreventsSourceConstruction() {
        val scheduler = TestCoroutineScheduler()
        val dispatcher = StandardTestDispatcher(scheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var current = true
        val extraction = extraction(scope) { current = false }
        var constructions = 0
        try {
            val result = scope.async {
                preparePlaybackSource(extraction, { current }, dispatcher) { _, _, _, _ -> constructions++ }
            }
            scheduler.runCurrent()
            assertTrue(extraction.metadata.done)
            assertTrue(result.isCancelled)
            assertEquals(0, constructions)
        } finally { scope.cancel() }
    }

    @Test fun cancellationBeforeTheWorkerStartsDoesNotStartExtractionOrConstructASource() {
        val player = TestCoroutineScheduler()
        val worker = TestCoroutineScheduler()
        val playerScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(player))
        val workerDispatcher = StandardTestDispatcher(worker)
        val workerScope = CoroutineScope(SupervisorJob() + workerDispatcher)
        val extraction = extraction(workerScope)
        var constructions = 0
        try {
            val result = playerScope.async {
                preparePlaybackSource(extraction, { true }, workerDispatcher) { _, _, _, _ -> constructions++ }
            }
            player.runCurrent()
            result.cancel()
            worker.runCurrent()
            player.runCurrent()
            assertTrue(result.isCancelled)
            assertEquals(0, constructions)
            assertFalse(extraction.stream.done)
            assertFalse(extraction.metadata.done)
        } finally {
            playerScope.cancel()
            workerScope.cancel()
        }
    }

    private fun extraction(scope: CoroutineScope, metadataWork: () -> Unit = {}) = Extraction(
        Promise(Metadata(id = "video"), scope, autostart = false) { metadataWork() },
        Promise(Stream(), scope, autostart = false) {},
        Promise(ChapterList(), scope, autostart = false) { error("Optional chapters must remain idle") },
    )
}
