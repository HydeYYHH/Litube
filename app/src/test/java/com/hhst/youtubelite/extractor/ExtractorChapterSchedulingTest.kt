package com.hhst.youtubelite.extractor

import com.hhst.youtubelite.diagnostics.DiagnosticContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Media preparation leaves optional chapter IO to the actual chapter consumer. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExtractorChapterSchedulingTest {
    private class GatedHost : PlaybackHost {
        val streamGate = CompletableDeferred<Unit>()
        val chaptersCalls = AtomicInteger(0)
        private val diagnostics = object : EngineDiagnostics {
            override fun event(stage: String, profile: String, detail: String, elapsedMillis: Long, httpStatus: Int) {}
        }
        override fun context(videoId: String, fresh: Boolean, catalog: Boolean, demand: PlaybackDemand?,
                             taskCurrent: () -> Boolean, deadlineNanos: Long, playbackPriority: Boolean,
                             diagnosticContext: DiagnosticContext): ExtractionContext =
            ExtractionContext(YoutubeWebSession("offline", WebAccount.ANONYMOUS, 0, null, null, null, null, "UA", 0, null, "test", JsonObject(emptyMap())) { "" },
                object : ExtractionTransport {
                    override fun get(context: ExtractionContext, url: String, headers: Map<String, List<String>>) = throw IOException("offline scheduling test")
                    override fun post(context: ExtractionContext, url: String, headers: Map<String, List<String>>, body: ByteArray) = throw IOException("offline scheduling test")
                },
                false, catalog, playbackPriority, "", deadlineNanos, taskCurrent, diagnostics)
        override fun resolve(videoId: String, context: ExtractionContext, demand: PlaybackDemand?, fresh: Boolean): MscPlayback.Resolved {
            runBlocking { streamGate.await() }
            val stream = Stream(formats = emptyList())
            return MscPlayback.Resolved(Metadata(videoId), stream)
        }
        override fun chapters(videoId: String, context: ExtractionContext): List<Chapter> {
            chaptersCalls.incrementAndGet()
            return listOf(Chapter("c", 0, null))
        }
        override fun deferredClients(videoId: String): Set<StreamClient> = emptySet()
        override fun cache(inner: Cache, context: () -> ExtractionContext): Cache = inner
        override fun invalidateStream(videoId: String) {}
        override fun scopeHint(): String = "offline"
        override fun recoveryScope(): String = "offline"
    }

    @Test fun settledSpeculativeMediaDoesNotStartTheChapterRead() = runTest {
        val host = GatedHost()
        host.streamGate.complete(Unit)
        val preparation = Extractor(FakeCache(), this, host).prefetch("abcdefghijk", null)
        val extraction = preparation.extraction
        runCurrent()
        assertTrue(extraction.stream.done)
        assertTrue(extraction.metadata.done)
        assertEquals(0, host.chaptersCalls.get())
        assertFalse(extraction.chapters.done)
        val chapters = extraction.chapters.await()
        extraction.chapters.await()
        assertEquals(1, host.chaptersCalls.get())
        assertEquals(1, chapters.chapters.size)
        preparation.cancel()
    }

    @Test fun anExplicitChapterConsumerStillStartsTheReadOnDemand() {
        val host = GatedHost()
        val extraction = Extractor(FakeCache(), host = host).extract("abcdefghijk")
        val chapters = extraction.chapters.get(5, TimeUnit.SECONDS)
        assertEquals(1, host.chaptersCalls.get())
        assertEquals(1, chapters.chapters.size)
        host.streamGate.complete(Unit)
        assertTrue(extraction.stream.get(5, TimeUnit.SECONDS).formats.isEmpty())
    }
}
