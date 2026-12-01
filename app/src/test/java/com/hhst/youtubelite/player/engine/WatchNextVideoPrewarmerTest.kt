@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player.engine

import android.content.ContextWrapper
import android.view.SurfaceView
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.hhst.youtubelite.cast.CastController
import com.hhst.youtubelite.core.JsonCache
import com.hhst.youtubelite.diagnostics.DiagnosticContext
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.MemoryPrefStore
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.*
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.player.datasource.CodecCapabilities
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerTracking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchNextVideoPrewarmerTest {

    @Before fun decoderSupport() = CodecCapabilities.setDecodersForTest(
        mapOf(
            "audio/mp4a-latm" to listOf(CodecCapabilities.Decoder(false) { true }),
            "video/x-vnd.on2.vp9" to listOf(CodecCapabilities.Decoder(true) { true }),
        ),
    )

    @After fun resetDecoderSupport() = CodecCapabilities.resetForTest()

    private fun session() = YoutubeWebSession(
        "key", WebAccount.ANONYMOUS, 0, null, null, null, null,
        "ua", 0, null, "test", JsonObject(emptyMap()), SessionCredentials { "" },
    )

    private fun plan() = MediaRequestPlan(
        session(), StreamClient.VISIONOS, MediaProtocol.HTTPS, MediaRange.QUERY, resourceLength = 5_000_000L,
    )

    private fun videoFormat(itag: Int, height: Int, bitrate: Int) = Format(
        itag = itag, url = "https://rr1.googlevideo.com/videoplayback?id=next&itag=$itag&clen=5000000",
        mimeType = "video/webm", codec = "vp9", height = height, fps = 30, bitrate = bitrate, videoOnly = true,
        initStart = 0, initEnd = 700, indexStart = 701, indexEnd = 1500, requestPlan = plan(),
    )

    private fun audioFormat(itag: Int, bitrate: Int) = Format(
        itag = itag, url = "https://rr1.googlevideo.com/videoplayback?id=next&itag=$itag&clen=5000000",
        mimeType = "audio/mp4", codec = "mp4a.40.2", bitrate = bitrate, audioOnly = true,
        audioTrackId = "en", audioTrackOriginal = true,
        initStart = 0, initEnd = 300, indexStart = 301, indexEnd = 900, requestPlan = plan(),
    )

    private class MemoryCache : Cache {
        private val meta = HashMap<String, Metadata>()
        private val streams = HashMap<String, Stream>()
        private val chapters = HashMap<String, ChapterList>()
        override fun getMetadata(videoId: String) = meta[videoId]
        override fun putMetadata(videoId: String, metadata: Metadata) { meta[videoId] = metadata }
        override fun getStream(videoId: String) = streams[videoId]
        override fun putStream(videoId: String, stream: Stream) { streams[videoId] = stream }
        override fun invalidateStream(videoId: String) { streams.remove(videoId) }
        override fun getChapters(videoId: String) = chapters[videoId]
        override fun putChapters(videoId: String, chapters: ChapterList) { this.chapters[videoId] = chapters }
    }

    private inner class StubHost(private val formats: List<Format>) : PlaybackHost {
        val streamCalls = ArrayList<String>()
        private val caches = mutableMapOf<String, MemoryCache>()
        private val diagnostics = object : EngineDiagnostics {
            override fun event(stage: String, profile: String, detail: String, elapsedMillis: Long, httpStatus: Int) {}
        }

        override fun context(
            videoId: String, fresh: Boolean, catalog: Boolean, demand: PlaybackDemand?,
            taskCurrent: () -> Boolean, deadlineNanos: Long, playbackPriority: Boolean,
            diagnosticContext: DiagnosticContext,
        ) = ExtractionContext(
            session(),
            object : ExtractionTransport {
                override fun get(context: ExtractionContext, url: String, headers: Map<String, List<String>>): PageResponse = error("offline")
                override fun post(context: ExtractionContext, url: String, headers: Map<String, List<String>>, body: ByteArray): PageResponse = error("offline")
            },
            false, catalog, playbackPriority, demand?.cacheKey().orEmpty(), deadlineNanos, taskCurrent, diagnostics,
        )

        override fun resolve(videoId: String, context: ExtractionContext, demand: PlaybackDemand?, fresh: Boolean): MscPlayback.Resolved {
            streamCalls.add(videoId)
            return MscPlayback.Resolved(Metadata(id = videoId, title = "Title $videoId"), Stream(formats = formats))
        }

        override fun cache(inner: Cache, context: () -> ExtractionContext): Cache = object : Cache {
            private fun scoped() = caches.getOrPut(context().demandKey) { MemoryCache() }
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
        override fun scopeHint() = "watch-prewarm-test"
        override fun recoveryScope() = "watch-prewarm-test"
    }

    @Test fun wifiPrewarmsExtractionAndDashHeadsWhileMeteredAndDataSaverOnlyPrefetchStream() = runTest {
        val host = StubHost(listOf(videoFormat(247, 720, 1_500_000), videoFormat(248, 1080, 3_000_000), audioFormat(140, 128_000)))
        val extractor = Extractor(MemoryCache(), this, host)
        val warmed = ArrayList<List<Format>>()
        var metered = false
        var dataSaver = false
        var privateMode = false

        val prewarmer = WatchNextVideoPrewarmer(
            extractor = extractor,
            prewarmHeads = { warmed.add(it) },
            isMetered = { metered },
            isDataSaver = { dataSaver },
            privateBrowsing = { privateMode },
            sessionGeneration = { 1L },
            isDecodable = { true },
            scope = this,
        )

        val demand = PlaybackDemand(height = 720, audioTrack = null, audioOnly = false, videoCodecPrefixes = setOf("vp9"))
        prewarmer.prewarm("nextvideo01", demand, preferredQuality = "720p")
        // Duplicate call for same key is ignored.
        prewarmer.prewarm("nextvideo01", demand, preferredQuality = "720p")
        advanceUntilIdle()

        assertEquals(listOf("nextvideo01"), host.streamCalls)
        assertEquals(1, warmed.size)
        assertEquals(listOf(247, 140), warmed.single().map { it.itag })

        metered = true
        prewarmer.prewarm("nextvideo02", demand, preferredQuality = "720p")
        advanceUntilIdle()
        assertEquals(listOf("nextvideo01", "nextvideo02"), host.streamCalls)
        assertEquals(1, warmed.size)

        metered = false
        dataSaver = true
        prewarmer.prewarm("nextvideo03", demand, preferredQuality = "720p")
        advanceUntilIdle()
        // Data Saver skips both extraction and media head bytes completely.
        assertEquals(listOf("nextvideo01", "nextvideo02"), host.streamCalls)
        assertEquals(1, warmed.size)

        // Private browsing skips extraction completely.
        dataSaver = false
        privateMode = true
        prewarmer.prewarm("nextvideo04", demand, preferredQuality = "720p")
        advanceUntilIdle()
        assertEquals(listOf("nextvideo01", "nextvideo02"), host.streamCalls)
        assertEquals(1, warmed.size)
    }

    @Test fun decoupledProgressPulseSkipsUiStateCopiesAndTriggersTailPrewarm() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val host = StubHost(listOf(videoFormat(247, 720, 1_500_000), audioFormat(140, 128_000)))
            val extractor = Extractor(MemoryCache(), this, host)
            val warmed = ArrayList<List<Format>>()
            val prewarmer = WatchNextVideoPrewarmer(
                extractor = extractor,
                prewarmHeads = { warmed.add(it) },
                isMetered = { false },
                isDataSaver = { false },
                privateBrowsing = { false },
                sessionGeneration = { 1L },
                isDecodable = { true },
                scope = this,
            )

            val highFreqEvents = ArrayList<Boolean>()
            val snapshotFlow = MutableStateFlow(PlaybackSnapshot())
            val progressFlow = MutableStateFlow(PlaybackProgressPulse())
            val diagnosticsFlow = MutableStateFlow(PlaybackDiagnostics())
            val engine = object : PlaybackApi {
                override val snapshot: StateFlow<PlaybackSnapshot> = snapshotFlow.asStateFlow()
                override val progress: StateFlow<PlaybackProgressPulse> = progressFlow.asStateFlow()
                override val diagnostics: StateFlow<PlaybackDiagnostics> = diagnosticsFlow.asStateFlow()
                override fun setProgressHighFrequency(enabled: Boolean) { highFreqEvents.add(enabled) }
                override fun prefetchDemand(videoId: String) = PlaybackDemand(720, null, false, setOf("vp9"))
                override fun play(urlOrId: String) {}
                override fun retry() {}
                override fun stop() {}
                override fun setVideoSurface(surface: SurfaceView?) {}
                override fun playOrPause() {}
                override fun play() {}
                override fun pause() {}
                override fun pauseLocal() {}
                override fun markReceiverIdentity(videoId: String, title: String, author: String?) {}
                override fun seekTo(positionMs: Long) {}
                override fun seekRelative(offsetMs: Long) {}
                override fun setSpeed(speed: Float) {}
                override fun setSpeedHold(active: Boolean) {}
                override fun setLoopMode(mode: LoopMode) {}
                override fun setQuality(label: String?) {}
                override fun setSubtitle(trackKey: String?) = true
                override fun setAudioTrack(trackKey: String?) {}
                override fun currentCastSource(): CastSource? = null
                override fun currentMuxedCastSource(): CastSource? = null
                override fun refreshCastUrl(token: String, videoId: String?, itag: Int?): String? = null
                override fun attachCastPlayer(delegate: Player?) = false
                override fun setQueueNavigation(hasNext: Boolean, hasPrevious: Boolean) {}
                override fun cancelSponsorSkip() {}
                override fun skipSponsorNow() {}
                override fun skipSponsorChipSegment() {}
                override fun cancelPending(pausePlayback: Boolean) {}
                override var onEnded: (() -> Unit)? = null
                override var onCastError: (() -> Unit)? = null
                override var onCastManifestReload: (() -> Unit)? = null
                override var onWatchContext: ((String, PlayerTracking?, Long) -> Unit)? = null
            }

            val noopCache = object : JsonCache {
                override fun <T : Any> get(key: String, type: Class<T>): T? = null
                override fun put(key: String, value: Any, ttlMs: Long) {}
                override fun invalidate(key: String) {}
            }
            val prefs = ExtensionManager(MemoryPrefStore().apply {
                putBool(PreferenceKeys.ENABLE_AUTOPLAY, true)
            })
            val queue = QueueRepository(noopCache)
            val vm = PlayerViewModel(
                engine = engine,
                queue = queue,
                prefs = prefs,
                cache = noopCache,
                cast = CastController(ContextWrapper(null), OkHttpClient()),
                nextVideo = { "autoplayNxt" },
                identityChanges = emptyFlow(),
                watchNextPrewarmer = prewarmer,
            )

            try {
                vm.openVideo("curvideo123")
                snapshotFlow.value = PlaybackSnapshot(
                    videoId = "curvideo123",
                    title = "Current",
                    prepared = true,
                    isPlaying = true,
                    userWantsPlay = true,
                    durationMs = 60_000L,
                )
                advanceUntilIdle()

                vm.onHideControls()
                advanceUntilIdle()
                assertFalse(highFreqEvents.last())

                var uiEmissions = 0
                val collector = launch(dispatcher) {
                    vm.uiState.collect { uiEmissions++ }
                }
                // Cross the 3s hasPrevious threshold once (flips hasPrevious -> +1).
                progressFlow.value = PlaybackProgressPulse(5_000L, 20_000L)
                advanceUntilIdle()
                val baselineEmissions = uiEmissions
                assertTrue(vm.uiState.value.hasPrevious)

                for (pos in listOf(6_000L, 10_000L, 15_000L, 25_000L, 35_000L)) {
                    progressFlow.value = PlaybackProgressPulse(pos, pos + 15_000L)
                    diagnosticsFlow.value = PlaybackDiagnostics(renderedFrames = (pos / 1000).toInt(), sampledAt = pos)
                }
                advanceUntilIdle()
                assertEquals(35_000L, vm.positionState.value)
                assertEquals(50_000L, vm.bufferedPositionState.value)
                assertEquals(35, vm.diagnosticsState.value.renderedFrames)
                assertEquals(baselineEmissions, uiEmissions)
                assertTrue(host.streamCalls.isEmpty())

                // <= 15s remaining triggers the autoplay prewarmer.
                progressFlow.value = PlaybackProgressPulse(48_000L, 60_000L)
                advanceUntilIdle()
                assertEquals(listOf("autoplayNxt"), host.streamCalls)
                assertEquals(1, warmed.size)

                collector.cancel()
            } finally {
                vm.viewModelScope.cancel()
                prewarmer.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
