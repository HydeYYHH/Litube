package com.hhst.youtubelite.music.playback

import androidx.media3.datasource.DataSource
import com.hhst.youtubelite.diagnostics.DiagnosticContext
import com.hhst.youtubelite.extractor.*
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import com.hhst.youtubelite.player.datasource.CodecCapabilities
import com.hhst.youtubelite.player.datasource.StreamSelection
import com.hhst.youtubelite.player.datasource.YoutubePlaybackCacheKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MusicNextTrackPrewarmerTest {
    @Before fun decoderSupport() = CodecCapabilities.setDecodersForTest(mapOf(
        "audio/mp4a-latm" to listOf(CodecCapabilities.Decoder(false) { true }),
        "audio/eac3" to emptyList(),
    ))
    @After fun resetDecoderSupport() = CodecCapabilities.resetForTest()

    private val demand = PlaybackDemand(720, null, true, setOf("avc", "vp09"))
    private fun session() = YoutubeWebSession(
        "key", WebAccount.ANONYMOUS, 0, null, null, null, null,
        "ua", 0, null, "test", JsonObject(emptyMap()), SessionCredentials { "" },
    )

    @Test fun headBytesNeverExceeds128KiBAndHonorsContentLength() {
        val plan = MediaRequestPlan(session(), StreamClient.VISIONOS, MediaProtocol.HTTPS, MediaRange.QUERY, resourceLength = 5_000_000L)
        val large = Format(url = "https://rr.googlevideo.com/videoplayback", bitrate = 128_000, audioOnly = true, initStart = 0, initEnd = 1024, indexStart = 1025, indexEnd = 4095, requestPlan = plan)
        val capped = MusicNextTrackPrewarmer.computeHeadBytes(large)
        assertTrue(capped <= MusicNextTrackPrewarmer.MAX_HEAD_BYTES)
        assertEquals(4096L + 64L * 1024L, capped)

        val hugeIndex = large.copy(indexEnd = 200_000)
        assertEquals(MusicNextTrackPrewarmer.MAX_HEAD_BYTES, MusicNextTrackPrewarmer.computeHeadBytes(hugeIndex))

        val tinyPlan = MediaRequestPlan(session(), StreamClient.VISIONOS, MediaProtocol.HTTPS, MediaRange.QUERY, resourceLength = 32_000L)
        val tiny = large.copy(requestPlan = tinyPlan)
        assertEquals(32_000L, MusicNextTrackPrewarmer.computeHeadBytes(tiny))
    }

    private fun audio(itag: Int, bitrate: Int, track: String = "en", original: Boolean = true) = Format(
        url = "https://rr.googlevideo.com/videoplayback?id=next&itag=$itag&clen=5000000",
        itag = itag, bitrate = bitrate, codec = "mp4a.40.2", mimeType = "audio/mp4",
        audioOnly = true, audioTrackId = track,
        audioTrackOriginal = original, initStart = 0, initEnd = 1024, indexStart = 1025,
        indexEnd = 4095, requestPlan = MediaRequestPlan(session(), StreamClient.VISIONOS,
            MediaProtocol.HTTPS, MediaRange.QUERY, resourceLength = 5_000_000L))

    @Test fun warmHeadUsesThePlaybackOriginalTrackAndSelectedBitrate() {
        val low = audio(140, 128_000)
        val high = audio(141, 256_000)
        val dub = audio(250, 320_000, "es", original = false)
        val formats = listOf(dub, high, low)
        val playback = StreamSelection.selectAudioBitrate(StreamSelection.directAudioFormats(formats, null), 128_000)
        val warmed = MusicNextTrackPrewarmer.selectAudioFormat(formats, demand, 128_000)
        assertSame(low, warmed)
        assertEquals(YoutubePlaybackCacheKey.of(playback!!), YoutubePlaybackCacheKey.of(warmed!!))
        assertTrue(MusicNextTrackPrewarmer.computeHeadBytes(warmed) <= MusicNextTrackPrewarmer.MAX_HEAD_BYTES)
    }

    @Test fun anExplicitTrackUsesItsOwnBitrateLadder() {
        val original = audio(141, 256_000)
        val dubLow = audio(249, 96_000, "es", original = false)
        val dubHigh = audio(250, 192_000, "es", original = false)
        assertSame(dubLow, MusicNextTrackPrewarmer.selectAudioFormat(
            listOf(original, dubHigh, dubLow), demand.copy(audioTrack = "es"), 128_000))
    }

    @Test fun warmHeadAndPlaybackShareAudioCapabilityFilteringInBothModes() {
        val aac = audio(140, 128_000)
        val unsupported = audio(328, 392_074).copy(codec = "ec-3")
        val dub = audio(141, 256_000, "es", original = false)
        val formats = listOf(unsupported, dub, aac)
        for (audioOnly in listOf(true, false)) for (bitrate in listOf(null, 128_000)) {
            val playback = StreamSelection.selectAudioBitrate(
                StreamSelection.directAudioFormats(formats, null), bitrate)
            val warmed = MusicNextTrackPrewarmer.selectAudioFormat(
                formats, demand.copy(audioOnly = audioOnly), bitrate)
            assertSame(aac, playback)
            assertSame(playback, warmed)
            assertEquals(YoutubePlaybackCacheKey.of(playback!!), YoutubePlaybackCacheKey.of(warmed!!))
        }
        assertNull(MusicNextTrackPrewarmer.selectAudioFormat(
            listOf(unsupported, dub), demand, null))
    }

    @Test fun aNonRangedPlaybackTrackDoesNotWarmADifferentTrack() {
        val ranged = audio(140, 128_000)
        val progressive = audio(141, 256_000).copy(initStart = -1, initEnd = -1, indexStart = -1, indexEnd = -1)
        assertNull(MusicNextTrackPrewarmer.selectAudioFormat(listOf(ranged, progressive), demand, null))
        assertSame(ranged, MusicNextTrackPrewarmer.selectAudioFormat(
            listOf(ranged, progressive), demand.copy(audioOnly = false), null))
    }

    @Test fun completedWarmupReusesTheExactPlaybackDemandWithoutMediaReadsOnMeteredNetwork() = runTest {
        val host = DemandHost()
        val extractor = Extractor(FakeCache(), this, host)
        val prewarmer = MusicNextTrackPrewarmer(extractor, unusedSources(), { true }, { false }, { 1L }, this)
        prewarmer.prewarm("abcdefghijk", demand, 128_000)
        runCurrent()
        assertEquals(listOf(demand), host.resolved)
        val playback = extractor.extract("abcdefghijk", demand = demand)
        playback.stream.await()
        playback.metadata.await()
        assertEquals(1, host.resolved.size)
        prewarmer.cancel()
    }

    @Test fun theLegacyEmptyCodecDemandNeedsAnotherResolutionForPlayback() = runTest {
        val host = DemandHost()
        val extractor = Extractor(FakeCache(), this, host)
        val legacy = demand.copy(height = 0, audioTrack = null, videoCodecPrefixes = emptySet())
        val warmup = extractor.prefetch("abcdefghijk", legacy)
        warmup.extraction.stream.await()
        warmup.extraction.metadata.await()
        warmup.cancel()
        extractor.extract("abcdefghijk", demand = demand).stream.await()
        assertEquals(listOf(legacy, demand), host.resolved)
    }

    @Test fun changingPlaybackModeUpdatesTheSameNextTracksPreparation() = runTest {
        val host = DemandHost()
        val prewarmer = MusicNextTrackPrewarmer(Extractor(FakeCache(), this, host), unusedSources(),
            { true }, { false }, { 1L }, this)
        prewarmer.prewarm("abcdefghijk", demand, 128_000)
        runCurrent()
        prewarmer.prewarm("abcdefghijk", demand, 128_000)
        runCurrent()
        val videoDemand = demand.copy(audioOnly = false)
        prewarmer.prewarm("abcdefghijk", videoDemand, 128_000)
        runCurrent()
        assertEquals(listOf(demand, videoDemand), host.resolved)
        prewarmer.cancel()
    }

    @Test fun dataSaverSkipsExtractionAndMediaReadsCompletely() = runTest {
        val host = DemandHost()
        val prewarmer = MusicNextTrackPrewarmer(
            Extractor(FakeCache(), this, host),
            unusedSources(),
            isMetered = { false },
            privateBrowsing = { false },
            sessionGeneration = { 1L },
            scope = this,
            isDataSaver = { true },
        )
        prewarmer.prewarm("abcdefghijk", demand, 128_000)
        runCurrent()
        assertTrue(host.resolved.isEmpty())
        prewarmer.cancel()
    }

    private fun unusedSources(): PlayerDataSource {
        val factory = DataSource.Factory { error("Metered prewarming must not read media") }
        return PlayerDataSource::class.java.declaredConstructors.single { it.parameterCount == 8 }.apply {
            isAccessible = true
        }.newInstance(factory, factory, factory, factory, null, null, null, null) as PlayerDataSource
    }

    /** Models the host's demand-scoped stream cache while executing the actual Extractor. */
    private inner class DemandHost : PlaybackHost {
        val resolved = mutableListOf<PlaybackDemand?>()
        private val caches = mutableMapOf<String, FakeCache>()
        private val diagnostics = object : EngineDiagnostics {
            override fun event(stage: String, profile: String, detail: String, elapsedMillis: Long, httpStatus: Int) {}
        }
        override fun context(videoId: String, fresh: Boolean, catalog: Boolean, demand: PlaybackDemand?,
            taskCurrent: () -> Boolean, deadlineNanos: Long, playbackPriority: Boolean,
            diagnosticContext: DiagnosticContext) = ExtractionContext(session(), object : ExtractionTransport {
                override fun get(context: ExtractionContext, url: String, headers: Map<String, List<String>>): PageResponse = error("offline")
                override fun post(context: ExtractionContext, url: String, headers: Map<String, List<String>>, body: ByteArray): PageResponse = error("offline")
            }, false, catalog, playbackPriority, demand?.cacheKey().orEmpty(), deadlineNanos, taskCurrent, diagnostics)
        override fun resolve(videoId: String, context: ExtractionContext, demand: PlaybackDemand?, fresh: Boolean): MscPlayback.Resolved {
            resolved += demand
            return MscPlayback.Resolved(Metadata(videoId), Stream())
        }
        override fun cache(inner: Cache, context: () -> ExtractionContext): Cache = object : Cache {
            private fun scoped() = caches.getOrPut(context().demandKey) { FakeCache() }
            override fun getMetadata(videoId: String) = scoped().getMetadata(videoId)
            override fun putMetadata(videoId: String, metadata: Metadata) = scoped().putMetadata(videoId, metadata)
            override fun getStream(videoId: String) = scoped().getStream(videoId)
            override fun putStream(videoId: String, stream: Stream) = scoped().putStream(videoId, stream)
            override fun getChapters(videoId: String) = scoped().getChapters(videoId)
            override fun putChapters(videoId: String, chapters: ChapterList) = scoped().putChapters(videoId, chapters)
            override fun invalidateStream(videoId: String) = scoped().invalidateStream(videoId)
        }
        override fun chapters(videoId: String, context: ExtractionContext) = emptyList<Chapter>()
        override fun deferredClients(videoId: String) = emptySet<StreamClient>()
        override fun invalidateStream(videoId: String) {}
        override fun scopeHint() = "prewarm-test"
        override fun recoveryScope() = "prewarm-test"
    }
}
