@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.diagnostics.DiagnosticContext
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.Cache
import com.hhst.youtubelite.extractor.Chapter
import com.hhst.youtubelite.extractor.ChapterList
import com.hhst.youtubelite.extractor.ExtractionContext
import com.hhst.youtubelite.extractor.ExtractionDiagnostics
import com.hhst.youtubelite.extractor.ExtractionTransport
import com.hhst.youtubelite.extractor.Extractor
import com.hhst.youtubelite.extractor.Metadata
import com.hhst.youtubelite.extractor.MscPlayback
import com.hhst.youtubelite.extractor.PageResponse
import com.hhst.youtubelite.extractor.PlaybackDemand
import com.hhst.youtubelite.extractor.PlaybackHost
import com.hhst.youtubelite.extractor.Stream
import com.hhst.youtubelite.extractor.StreamClient
import com.hhst.youtubelite.extractor.WebAccount
import com.hhst.youtubelite.extractor.YoutubeWebSession
import com.hhst.youtubelite.player.datasource.MediaSourceResolver
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import com.hhst.youtubelite.player.sponsor.SponsorBlockManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class HighResolutionPlaybackAndroidTest {
    @get:Rule val activity = ActivityScenarioRule(ComponentActivity::class.java)

    @Test fun manual1440And2160DecodeAndTheRememberedPreferenceSurvivesALowerResolutionVideo() = exercise(false)
    @Test fun recoveryWithNo2160TrackContinuesAt1080WithoutErasingTheRememberedPreference() = exercise(true)

    private fun exercise(recover: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val media = listOf(1080, 1440, 2160).associateWith { height ->
            instrumentation.context.assets.open("player/high-resolution/$height.ts").use { it.readBytes() }
        }
        val refusals = AtomicInteger()
        val refreshes = AtomicInteger()
        val media1080Requests = AtomicInteger()
        val media1440Requests = AtomicInteger()
        fun master(heights: List<Int>, failing: Boolean = false) = "#EXTM3U\n" + heights.joinToString("\n") { height ->
            val codec = if (height > 1080) "avc1.42c033" else "avc1.42c028"
            "#EXT-X-STREAM-INF:BANDWIDTH=${height * 1000},CODECS=\"$codec,mp4a.40.2\",RESOLUTION=${height * 16 / 9}x$height,FRAME-RATE=24\n" +
                "${if (failing && height == 2160) "refused-" else ""}$height.m3u8"
        }
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                return when (path) {
                    "/full.m3u8" -> MockResponse().setBody(master(listOf(1080, 1440, 2160)) +
                        "\n#EXT-X-STREAM-INF:BANDWIDTH=100000000,CODECS=\"avc1.64003e,mp4a.40.2\",RESOLUTION=15360x8640,FRAME-RATE=24\nunsupported.m3u8\n")
                    "/unsupported.m3u8" -> MockResponse().setResponseCode(500)
                    "/limited.m3u8" -> MockResponse().setBody(master(listOf(1080)))
                    "/failing.m3u8" -> MockResponse().setBody(master(listOf(1080, 1440, 2160), true))
                    "/refused-2160.ts" -> { refusals.incrementAndGet(); MockResponse().setResponseCode(403) }
                    else -> {
                        val height = path.substringAfterLast('/').substringAfterLast('-').substringBefore('.').toInt()
                        if (path.endsWith(".ts")) {
                            if (height == 1080) media1080Requests.incrementAndGet()
                            if (height == 1440) media1440Requests.incrementAndGet()
                            MockResponse().setHeader("Content-Type", "video/mp2t")
                                .setBody(Buffer().write(media.getValue(height)))
                        }
                        else MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:3\n#EXTINF:3.0,\n" +
                            "${path.substringAfterLast('/').substringBefore('.')}" + ".ts\n#EXT-X-ENDLIST\n")
                    }
                }
            } }
            start()
        }
        fun stream(path: String) = Stream().apply { hlsUrl = server.url(path).toString() }
        val full = stream("/full.m3u8")
        val limited = stream("/limited.m3u8")
        val initial = if (recover) stream("/failing.m3u8") else full
        fun metadata(id: String) = Metadata().apply { this.id = id; duration = 3 }
        val cached = object : Cache {
            override fun getMetadata(videoId: String) = metadata(videoId)
            override fun putMetadata(videoId: String, metadata: Metadata) = Unit
            override fun getStream(videoId: String) = when (videoId) {
                "hiResFirst1" -> initial
                "hiResLower1" -> limited
                else -> full
            }
            override fun putStream(videoId: String, stream: Stream) = Unit
            override fun invalidateStream(videoId: String) = Unit
            override fun getChapters(videoId: String) = ChapterList()
            override fun putChapters(videoId: String, chapters: ChapterList) = Unit
        }
        val session = YoutubeWebSession("high-resolution", WebAccount.ANONYMOUS, 0, null, null, null,
            "visitor", "fixture-UA", 0, null, "fixture", JsonObject(emptyMap()), { "" })
        val host = object : PlaybackHost {
            override fun context(videoId: String, fresh: Boolean, catalog: Boolean, demand: PlaybackDemand?,
                taskCurrent: () -> Boolean, deadlineNanos: Long, playbackPriority: Boolean, diagnosticContext: DiagnosticContext) =
                ExtractionContext(session, object : ExtractionTransport {
                    override fun get(context: ExtractionContext, url: String, headers: Map<String, List<String>>): PageResponse =
                        error("Unexpected extraction HTTP")
                    override fun post(context: ExtractionContext, url: String, headers: Map<String, List<String>>, body: ByteArray): PageResponse =
                        error("Unexpected extraction HTTP")
                }, false, catalog, playbackPriority, "", deadlineNanos, taskCurrent, ExtractionDiagnostics())
            override fun resolve(videoId: String, context: ExtractionContext, demand: PlaybackDemand?, fresh: Boolean): MscPlayback.Resolved {
                assertTrue(fresh)
                refreshes.incrementAndGet()
                return MscPlayback.Resolved(metadata(videoId), limited)
            }
            override fun chapters(videoId: String, context: ExtractionContext): List<Chapter> = emptyList()
            override fun deferredClients(videoId: String): Set<StreamClient> = emptySet()
            override fun cache(inner: Cache, context: () -> ExtractionContext): Cache = inner
            override fun invalidateStream(videoId: String) = Unit
            override fun scopeHint() = "high-resolution"
            override fun recoveryScope() = "high-resolution"
        }
        val state = MemoryJsonCache().apply { put("player:quality", "2160p", 60_000) }
        val prefs = GlobalContext.get().get<ExtensionManager>()
        val previous = listOf(PreferenceKeys.SKIP_SPONSORS, PreferenceKeys.SKIP_SELF_PROMO,
            PreferenceKeys.SKIP_POI_HIGHLIGHT, PreferenceKeys.REMEMBER_QUALITY).associateWith(prefs::isEnabled)
        val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = OkHttpClient()
        lateinit var engine: PlaybackEngine
        var player: ExoPlayer? = null
        lateinit var surface: SurfaceView
        val frameCounts = listOf(1080, 1440, 2160).associateWith { AtomicInteger() }
        val frameFormats = ConcurrentHashMap<Int, String>()
        val actualDecoder = AtomicReference("unknown")
        val decoderInitializations = AtomicInteger()
        val decodedStages = LinkedHashMap<String, String>()
        val frame1440Count = frameCounts.getValue(1440)
        var baselineCounters: DecoderCounters? = null
        var baselineRendered = 0
        var baselineFrames = 0
        fun captureFrameBaseline(height: Int) {
            baselineCounters = player!!.videoDecoderCounters
            baselineCounters?.ensureUpdated()
            baselineRendered = baselineCounters?.renderedOutputBufferCount ?: 0
            baselineFrames = frameCounts.getValue(height).get()
        }
        val frame1440OutputHeight = AtomicInteger(-1)
        fun copySurface(size: Int): Bitmap {
            val pixels = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val completed = CountDownLatch(1)
            val result = AtomicInteger(-1)
            instrumentation.runOnMainSync {
                PixelCopy.request(surface, pixels, { status -> result.set(status); completed.countDown() }, Handler(Looper.getMainLooper()))
            }
            assertTrue("PixelCopy must finish", completed.await(2, TimeUnit.SECONDS))
            try {
                assertEquals("PixelCopy must capture the rendered surface", PixelCopy.SUCCESS, result.get())
                return pixels
            } catch (failure: Throwable) {
                pixels.recycle()
                throw failure
            }
        }
        fun surfaceColor(): Int {
            val pixels = copySurface(32)
            return try { pixels.getPixel(16, 16) } finally { pixels.recycle() }
        }
        fun red(color: Int) = Color.red(color) > Color.green(color) + 8 && Color.red(color) > Color.blue(color) + 8
        fun blue(color: Int) = Color.blue(color) > Color.green(color) + 8 && Color.blue(color) > Color.red(color) + 8
        fun green(color: Int) = Color.green(color) > Color.blue(color) + 8 && Color.green(color) > Color.red(color) + 8
        fun rgb(color: Int) = "${Color.red(color)},${Color.green(color)},${Color.blue(color)}"
        fun failureSurfaceEvidence(height: Int, id: String): String {
            val pixels = copySurface(256)
            try {
                val grid = listOf(64, 128, 192).joinToString("/") { y ->
                    listOf(64, 128, 192).joinToString(";") { x -> rgb(pixels.getPixel(x, y)) }
                }
                val file = File(File(app.filesDir, "device-evidence").apply { mkdirs() }, "hd-$height-$id-failure.png")
                file.outputStream().use { pixels.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val fields = mapOf("grid" to grid, "decoder" to actualDecoder.get(),
                    "frame1080" to frameFormats[1080].orEmpty(), "frame1440" to frameFormats[1440].orEmpty(),
                    "frame2160" to frameFormats[2160].orEmpty(), "requests1080" to media1080Requests.get().toString(),
                    "requests1440" to media1440Requests.get().toString())
                DeviceEvidence.writeJson("hd-$height-$id-failure.json", JsonObject(fields.mapValues { JsonPrimitive(it.value) }).toString())
                return fields.entries.joinToString(" ") { "${it.key}=${it.value}" }
            } finally { pixels.recycle() }
        }
        activity.scenario.onActivity { screen -> surface = SurfaceView(screen); screen.setContentView(surface) }
        fun decoded(height: Int, id: String) {
            val deadline = SystemClock.elapsedRealtime() + 15_000
            var ready = false
            var evidence = "not_polled"
            var color = Color.BLACK
            while (!ready && SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync {
                    val counters = player!!.videoDecoderCounters
                    counters?.ensureUpdated()
                    val rendered = counters?.renderedOutputBufferCount ?: 0
                    val newOutput = if (counters === baselineCounters) rendered > baselineRendered else rendered > 0
                    val newFrames = frameCounts.getValue(height).get() - baselineFrames
                    val outputHeight = player!!.videoSize.height
                    evidence = "input=${player!!.videoFormat?.height} output=$outputHeight rendered=$rendered " +
                        "baselineRendered=$baselineRendered counterReplaced=${counters !== baselineCounters} " +
                        "newFrames=$newFrames playing=${player!!.isPlaying} error=${engine.snapshot.value.error != null} " +
                        "decoder=${actualDecoder.get()} decoderInitializations=${decoderInitializations.get()}"
                    ready = engine.snapshot.value.videoId == id && engine.snapshot.value.error == null &&
                        engine.snapshot.value.qualityLabel == "${height}p" && player!!.isPlaying &&
                        player!!.videoFormat?.height == height && newOutput && newFrames >= 2 &&
                        outputHeight == height
                }
                if (ready) {
                    color = surfaceColor()
                    ready = if (height == 1080) red(color) else blue(color)
                }
                if (!ready) Thread.sleep(40)
            }
            val failureEvidence = if (ready) "" else runCatching { failureSurfaceEvidence(height, id) }
                .getOrElse { "surface_evidence_failed=${it.javaClass.simpleName}" }
            assertTrue("Expected newly decoded and rendered $height for $id: $evidence rgb=${rgb(color)} $failureEvidence", ready)
            assertEquals("2160p", state.values["player:quality"])
            decodedStages["$id-$height"] = "$evidence rgb=${rgb(color)}"
        }
        try {
            previous.keys.forEach { prefs.setEnabled(it, it == PreferenceKeys.REMEMBER_QUALITY) }
            instrumentation.runOnMainSync {
                engine = PlaybackEngine(app, Extractor(cached, work, host), MediaSourceResolver(PlayerDataSource.create(app, http)),
                    state, prefs, SponsorBlockManager(http, prefs, work))
                player = engine.javaClass.getDeclaredField("player").apply { isAccessible = true }.get(engine) as ExoPlayer
                player!!.addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoDecoderInitialized(eventTime: EventTime, decoderName: String,
                        initializedTimestampMs: Long, initializationDurationMs: Long) {
                        actualDecoder.set(decoderName)
                        decoderInitializations.incrementAndGet()
                    }
                })
                player!!.setVideoFrameMetadataListener { _, _, format, output ->
                    frameCounts[format.height]?.incrementAndGet()
                    val outputDimensions = listOf("width", "height", "crop-left", "crop-top", "crop-right", "crop-bottom", "stride", "slice-height")
                        .filter { output?.containsKey(it) == true }.joinToString(",") { "$it=${output!!.getInteger(it)}" }
                    frameFormats[format.height] = "input=${format.width}x${format.height},decoded=${format.decodedWidth}x${format.decodedHeight},output=[$outputDimensions]"
                    if (format.height == 1440) {
                        frame1440OutputHeight.set(if (output?.containsKey("crop-bottom") == true && output.containsKey("crop-top"))
                            output.getInteger("crop-bottom") - output.getInteger("crop-top") + 1
                            else if (output?.containsKey("height") == true) output.getInteger("height") else -1)
                    }
                }
                engine.setVideoSurface(surface)
                engine.setLoopMode(LoopMode.LOOP_ONE)
                captureFrameBaseline(if (recover) 1080 else 2160)
                engine.play("hiResFirst1")
            }
            decoded(if (recover) 1080 else 2160, "hiResFirst1")
            if (recover) {
                assertTrue(refusals.get() > 0)
                assertEquals(1, refreshes.get())
            } else {
                val initialColor = surfaceColor()
                assertTrue("2160p fixture must render blue: ${rgb(initialColor)}", blue(initialColor))
                var renderedBeforeSelection = 0
                instrumentation.runOnMainSync {
                    player!!.videoDecoderCounters?.ensureUpdated()
                    renderedBeforeSelection = player!!.videoDecoderCounters?.renderedOutputBufferCount ?: 0
                    assertTrue(engine.snapshot.value.qualities.containsAll(listOf("1080p", "1440p", "2160p", "8640p")))
                    try {
                        engine.setQuality("8640p")
                        fail("An unsupported explicit selection must report unavailability")
                    } catch (_: QualityUnavailableException) {
                        assertEquals("2160p", engine.snapshot.value.qualityLabel)
                        assertEquals("2160p", state.values["player:quality"])
                        assertTrue(player!!.isPlaying)
                        assertNull(engine.snapshot.value.error)
                    }
                    engine.setQuality("1440p")
                }
                val deadline = SystemClock.elapsedRealtime() + 10_000
                var selected = false
                var selectionEvidence = "not_polled"
                var selectedColor = initialColor
                while (!selected && SystemClock.elapsedRealtime() < deadline) {
                    instrumentation.runOnMainSync {
                        player!!.videoDecoderCounters?.ensureUpdated()
                        val decodedHeight = player!!.videoFormat?.height
                        val outputHeight = player!!.videoSize.height
                        val rendered = player!!.videoDecoderCounters?.renderedOutputBufferCount ?: 0
                        val selectedHeights = player!!.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                            .flatMap { group -> (0 until group.length).filter(group::isTrackSelected).map { group.getTrackFormat(it).height } }
                        selectionEvidence = "decoded=$decodedHeight output=$outputHeight rendered=$rendered " +
                            "playing=${player!!.isPlaying} state=${player!!.playbackState} position=${player!!.currentPosition} " +
                            "selected=$selectedHeights pin=${engine.snapshot.value.qualityLabel} " +
                            "active=${engine.snapshot.value.activeQuality} error=${engine.snapshot.value.error != null} " +
                            "requests1440=${media1440Requests.get()} frames1440=${frame1440Count.get()} " +
                            "frameOutput1440=${frame1440OutputHeight.get()} renderedBefore=$renderedBeforeSelection " +
                            "decoder=${actualDecoder.get()} decoderInitializations=${decoderInitializations.get()}"
                        selected = decodedHeight == 1440 && outputHeight == 1440 && selectedHeights == listOf(1440) && player!!.isPlaying &&
                            engine.snapshot.value.error == null && rendered > renderedBeforeSelection && frame1440Count.get() >= 2
                    }
                    if (selected) {
                        selectedColor = surfaceColor()
                        selected = green(selectedColor)
                    }
                    if (!selected) Thread.sleep(40)
                }
                assertTrue("1440p must decode and render green: $selectionEvidence rgb=${rgb(selectedColor)}", selected)
                decodedStages["manual-1440"] = "$selectionEvidence rgb=${rgb(selectedColor)}"
                assertEquals("1440p", state.values["player:quality"])
                instrumentation.runOnMainSync { captureFrameBaseline(2160); engine.setQuality("2160p") }
                decoded(2160, "hiResFirst1")
            }
            instrumentation.runOnMainSync { captureFrameBaseline(1080); engine.play("hiResLower1") }
            decoded(1080, "hiResLower1")
            instrumentation.runOnMainSync {
                assertEquals(2160, engine.prefetchDemand("hiResNext01").height)
                assertNull(engine.snapshot.value.failureReport)
                captureFrameBaseline(2160)
                engine.play("hiResNext01")
            }
            decoded(2160, "hiResNext01")
            DeviceEvidence.writeJson("high-resolution-${if (recover) "recovery" else "manual"}.json",
                JsonObject(decodedStages.mapValues { JsonPrimitive(it.value) }).toString())
        } finally {
            instrumentation.runOnMainSync { player?.let { engine.stop(); it.release() } }
            work.cancel()
            http.connectionPool.evictAll(); http.dispatcher.executorService.shutdown()
            server.shutdown()
            previous.forEach { (key, enabled) -> prefs.setEnabled(key, enabled) }
        }
    }
}
