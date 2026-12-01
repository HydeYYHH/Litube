@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import android.graphics.Bitmap
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DecoderCounters
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.player.engine.PlaybackUiActions
import androidx.test.platform.app.InstrumentationRegistry
import android.view.KeyEvent
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.LibraryChanges
import com.hhst.youtubelite.data.media.MusicLibraryRepository
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.music.presentation.MusicTab
import com.hhst.youtubelite.music.presentation.MusicViewModel
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Real MusicActivity/Player/Back, complete 81-item queue and local HTTP. No external receiver. */
class MusicProgramReuseAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val run = requireNotNull(InstrumentationRegistry.getArguments().getString("evidenceRun"))
    private val expectedReuse = requireNotNull(InstrumentationRegistry.getArguments().getString("expectedMusicProgramReuse")).toBooleanStrict()

    @Test fun songCollectionRetainsItsPreparedProgramAcrossPlayerAndBack() = exercise(false)
    @Test fun libraryVideoCollectionRetainsItsProgramAndInvalidatesOnLibraryChange() = exercise(true)

    private fun exercise(video: Boolean) {
        val kind = if (video) MusicKind.VIDEO else MusicKind.SONG
        val label = if (video) "library-video" else "home-song"
        val output = File(app.filesDir, "music-program-reuse/$run/$label").apply { mkdirs() }
        val rows = JSONArray()
        val repositories = GlobalContext.get().get<ContentRepositories>()
        val musicField = repositories.javaClass.getDeclaredField("music\$delegate").apply { isAccessible = true }
        val oldDelegate = musicField.get(repositories)
        val queue = GlobalContext.get().get<QueueRepository>()
        var completed = false
        try {
            Wire(kind).use { wire ->
                OfflineWatchFixture("musicTest01", audioBitrates = if (video) emptyList() else listOf(128_000)).use { fixture ->
                    val playback = requireNotNull(fixture.model.musicPlayback)
                    val actualPlayer = fixture.engine.javaClass.getDeclaredField("player").apply { isAccessible = true }.get(fixture.engine) as ExoPlayer
                    val playbackRepository = playback.javaClass.getDeclaredField("repository").apply { isAccessible = true }
                    val oldPlaybackRepository = playbackRepository.get(playback)
                    val repository = MusicLibraryRepository(wire.repository(), repositories.localLibrary)
                    if (video) runBlocking(Dispatchers.IO) {
                        repositories.localLibrary.saveMusic(MusicEntry(MusicKind.ALBUM,
                            "Program fixture", browseId = "VLprogram"), true)
                    }
                    instrumentation.runOnMainSync {
                        musicField.set(repositories, lazyOf(repository))
                        playback.reset()
                        playbackRepository.set(playback, repository)
                        fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUTOPLAY, false)
                        fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, !video)
                        if (!video) {
                            fixture.model.onMusicVideoView(false)
                            assertFalse("Song scenario starts from Song presentation", fixture.model.uiState.value.musicVideoView)
                        }
                    }
                    try {
                        val intent = MusicActivity.intent(app, if (video) MusicTab.Library.browseId else "VLprogram")
                            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
                            .putExtra("playback_test", true)
                        ActivityScenario.launch<MusicActivity>(intent).use { scenario ->
                            lateinit var activity: MusicActivity
                            lateinit var browse: MusicViewModel
                            try {
                            scenario.onActivity {
                                activity = it
                                browse = it.javaClass.getDeclaredField("model").apply { isAccessible = true }.get(it) as MusicViewModel
                            }
                            File(output, "initial-context.json").writeText(JSONObject()
                                .put("actualTab", browse.state.value.tab.name)
                                .put("actualBrowseId", browse.state.value.request.browseId)
                                .put("expectedTab", if (video) "Library" else "Home")
                                .put("actualActivity", activity.javaClass.name).toString())
                            assertEquals("Direct production intent must retain its actual root TAB",
                                if (video) MusicTab.Library else MusicTab.Home, browse.state.value.tab)
                            if (video) {
                                fixture.await { PlaybackUiActions.hasTextAction("Program fixture") }
                                instrumentation.runOnMainSync { assertTrue(PlaybackUiActions.clickText("Program fixture")) }
                            }
                            fun awaitBrowse() {
                                fixture.await {
                                    activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
                                        !browse.state.value.loading && browse.state.value.page?.title == "Program fixture"
                                }
                                fixture.await { PlaybackUiActions.hasDescriptionAction(app.getString(R.string.music_play)) }
                            }
                            fun back() {
                                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                                awaitBrowse()
                                scenario.onActivity {
                                    assertSame("Back must retain the actual browse activity and VM", activity, it)
                                    assertSame(browse, it.javaClass.getDeclaredField("model").apply { isAccessible = true }.get(it))
                                }
                                // Exercise the actual foreground policy even when a test runner globally marks fixture scenes; this must preserve a fresh page.
                                instrumentation.runOnMainSync { browse.onForeground() }
                                awaitBrowse()
                            }
                            fun tap(): JSONObject {
                                val requests = wire.calls.get()
                                val bodyBytes = wire.receivedBytes.get()
                                val traffic = fixture.traffic.snapshot()
                                var oldAudioCounters: DecoderCounters? = null
                                var oldAudioOutputs = 0
                                instrumentation.runOnMainSync {
                                    oldAudioCounters = actualPlayer.audioDecoderCounters
                                    oldAudioCounters?.ensureUpdated()
                                    oldAudioOutputs = oldAudioCounters?.renderedOutputBufferCount ?: 0
                                }
                                val started = SystemClock.elapsedRealtimeNanos()
                                instrumentation.runOnMainSync {
                                    assertTrue(PlaybackUiActions.clickDescription(app.getString(R.string.music_play)))
                                }
                                fixture.await {
                                    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                                        .any { it is MusicPlayerActivity } &&
                                        PlaybackUiActions.hasTextAction(app.getString(R.string.music_song))
                                }
                                fixture.await {
                                    fixture.engine.snapshot.value.isPlaying && fixture.model.uiState.value.queueEntryId == "e0"
                                }
                                if (fixture.model.uiState.value.musicVideoView != video) {
                                    instrumentation.runOnMainSync {
                                        assertTrue(PlaybackUiActions.clickText(app.getString(if (video) R.string.music_video else R.string.music_song)))
                                    }
                                }
                                fixture.await { fixture.model.uiState.value.musicVideoView == video }
                                if (video) {
                                    fixture.await { fixture.model.uiState.value.musicVideoView && fixture.engine.snapshot.value.firstFrameRendered }
                                } else {
                                    fixture.await {
                                        val counters = actualPlayer.audioDecoderCounters
                                        counters?.ensureUpdated()
                                        counters != null && counters.renderedOutputBufferCount >
                                            if (counters === oldAudioCounters) oldAudioOutputs else 0
                                    }
                                }
                                val readyMs = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
                                var audioOutputBuffers: Int? = null
                                var selectedVideoTracks = -1
                                var actualAudioOnly = false
                                var audioMime: String? = null
                                var audioBitrate = -1
                                instrumentation.runOnMainSync {
                                    assertEquals("Readiness must match the requested actual presentation", video, fixture.model.uiState.value.musicVideoView)
                                    selectedVideoTracks = actualPlayer.currentTracks.groups.count { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                                    actualAudioOnly = fixture.engine.javaClass.getDeclaredField("audioOnlyOutput").apply { isAccessible = true }.getBoolean(fixture.engine)
                                    audioMime = actualPlayer.audioFormat?.sampleMimeType
                                    audioBitrate = actualPlayer.audioFormat?.bitrate ?: -1
                                    if (video) assertTrue("Video scenario selects a real video track", selectedVideoTracks > 0)
                                    else {
                                        assertTrue("Song scenario requests audio-only media", actualAudioOnly)
                                        assertEquals("Song scenario has no selected video track", 0, selectedVideoTracks)
                                        assertNotNull("Song scenario has an actual decoder audio format", audioMime)
                                    }
                                    val counters = actualPlayer.audioDecoderCounters
                                    counters?.ensureUpdated()
                                    audioOutputBuffers = counters?.renderedOutputBufferCount
                                }
                                assertEquals((0..80).map { "e$it" }, queue.state.value.items.map { it.entryId })
                                assertEquals((0..80).map { "Track $it" }, queue.state.value.items.map { it.title })
                                // Readiness is a render/playing-state observation, not an assertion of physical first sound or a native frame-deadline result.
                                return JSONObject().put("uiAndPlaybackReadyMs", readyMs)
                                    .put("readinessEndpoint", if (video) "actual Video tab and first rendered frame" else "audio decoder output buffers accepted by sink")
                                    .put("audioOutputBuffers", audioOutputBuffers)
                                    .put("decodedAudioBitrateWhenAvailable", fixture.engine.snapshot.value.diagnostics.audioBitrate)
                                    .put("actualVideoMode", fixture.model.uiState.value.musicVideoView)
                                    .put("actualSelectedVideoTracks", selectedVideoTracks)
                                    .put("actualAudioOnlyRequested", actualAudioOnly)
                                    .put("actualAudioDecoderMime", audioMime)
                                    .put("actualAudioDecoderBitrate", audioBitrate)
                                    .put("paginationRequests", wire.calls.get() - requests)
                                    .put("paginationResponseBytesReceived", wire.receivedBytes.get() - bodyBytes)
                                    .put("mediaTrafficDuringAction", fixture.traffic.delta(traffic))
                            }
                            awaitBrowse()
                            repeat(12) { sample ->
                                instrumentation.runOnMainSync { browse.refresh() }
                                awaitBrowse()
                                val cold = tap()
                                assertEquals(6, cold.getInt("paginationRequests"))
                                back()
                                val repeated = tap()
                                assertEquals(if (expectedReuse) 0 else 6, repeated.getInt("paginationRequests"))
                                if (expectedReuse) assertEquals(0L, repeated.getLong("paginationResponseBytesReceived"))
                                else assertEquals(cold.getLong("paginationResponseBytesReceived"), repeated.getLong("paginationResponseBytesReceived"))
                                back()
                                val pageReads = wire.pageReads.get()
                                instrumentation.runOnMainSync {
                                    LibraryChanges.changed()
                                }
                                if (video) fixture.await { wire.pageReads.get() > pageReads && !browse.state.value.loading }
                                else instrumentation.waitForIdleSync()
                                awaitBrowse()
                                val refreshed = tap()
                                assertEquals(6, refreshed.getInt("paginationRequests"))
                                assertEquals(cold.getLong("paginationResponseBytesReceived"), refreshed.getLong("paginationResponseBytesReceived"))
                                back()
                                rows.put(JSONObject().put("sample", sample).put("excludedWarmup", sample < 5)
                                    .put("cold", cold).put("repeat", repeated).put("invalidated", refreshed)
                                    .put("invalidation", "LibraryChanges.changed"))
                                File(output, "partial.json").writeText(JSONObject().put("rows", rows).toString())
                            }
                            instrumentation.waitForIdleSync()
                            SystemClock.sleep(400)
                            val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                            try { File(output, "after-back.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                            finally { image.recycle() }
                            } catch (failure: Throwable) {
                                runCatching {
                                    File(output, "failure-state.json").writeText(JSONObject()
                                        .put("error", failure.toString())
                                        .put("browseScenario", scenario.state.toString())
                                        .put("browseState", browse.state.value.toString())
                                        .put("playerUi", fixture.model.uiState.value.toString())
                                        .put("engine", fixture.engine.snapshot.value.toString()).toString())
                                    instrumentation.uiAutomation.takeScreenshot()?.let { screenshot ->
                                        try { File(output, "failure-ui.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                                        finally { screenshot.recycle() }
                                    }
                                }
                                throw failure
                            }
                        }
                        completed = true
                    } finally {
                        instrumentation.runOnMainSync {
                            fixture.model.onMiniClose()
                            playback.reset()
                            playbackRepository.set(playback, oldPlaybackRepository)
                            musicField.set(repositories, oldDelegate)
                        }
                    }
                    File(output, "media-traffic.json").writeText(fixture.traffic.report().toString())
                }
            }
        } finally {
            instrumentation.runOnMainSync { musicField.set(repositories, oldDelegate) }
            File(output, "result.json").writeText(JSONObject().put("complete", completed).put("evidenceRun", run)
                .put("kind", kind.name).put("expectedReuse", expectedReuse).put("rows", rows)
                .put("measuredSamples", rows.length().coerceAtMost(12) - minOf(5, rows.length()))
                .put("originalBrowseActivityAndVmRetained", completed).put("completeQueueEntries", 81)
                .put("physicalFirstSoundTested", false).put("nativeDeadlinePassed", false)
                .put("wholePlaybackRound", false).put("wholeApiRound", false).put("receiverContacted", false).toString())
        }
    }

    private class Wire(private val kind: MusicKind) : NanoHTTPD("127.0.0.1", 0), AutoCloseable {
        val calls = AtomicInteger()
        val pageReads = AtomicInteger()
        val receivedBytes = AtomicLong()
        private val http = OkHttpClient()
        private fun entry(index: Int) = MusicEntry(kind, "Track $index",
            videoId = if (index % 2 == 0) "musicTest01" else "musicTest02", entryId = "e$index")
        // Enough real initial rows keep automatic viewport pagination out of the button-to-program measurement; six more pages remain behind Play.
        private val collection = MusicPage(title = "Program fixture", subtitle = "81 tracks", next = "p1", primaryShelfIndex = 0,
            sections = listOf(MusicSection("Tracks", (0..20).map(::entry))))
        init { start() }
        override fun serve(session: IHTTPSession): Response {
            val page = session.uri.removePrefix("/page/").toInt()
            require(page in 1..6)
            calls.incrementAndGet()
            Thread.sleep(120)
            val entries = JSONArray((1..10).map { offset ->
                val value = entry(20 + (page - 1) * 10 + offset)
                JSONObject().put("title", value.title).put("videoId", value.videoId).put("entryId", value.entryId)
            })
            val body = JSONObject().put("entries", entries).put("next", if (page == 6) JSONObject.NULL else "p${page+1}").toString().toByteArray()
            return newFixedLengthResponse(Response.Status.OK, "application/json", body.inputStream(), body.size.toLong())
        }
        fun repository(): MusicRepository = object : MusicRepository {
            override suspend fun page(request: MusicRequest): MusicPage {
                pageReads.incrementAndGet()
                return if (request.browseId == MusicTab.Library.browseId)
                    MusicPage(title = "Library fixture", sections = listOf(MusicSection("Albums", listOf(
                        MusicEntry(MusicKind.ALBUM, "Program fixture", browseId = "VLprogram"))))) else collection
            }
            override suspend fun next(cursor: String): MusicPage = withContext(Dispatchers.IO) {
                val number = cursor.removePrefix("p").toInt()
                val value = http.newCall(Request.Builder().url("http://127.0.0.1:$listeningPort/page/$number").build()).execute().use {
                    check(it.isSuccessful)
                    val bytes = requireNotNull(it.body).bytes(); receivedBytes.addAndGet(bytes.size.toLong()); JSONObject(String(bytes, Charsets.UTF_8))
                }
                val array = value.getJSONArray("entries")
                MusicPage(next = value.optString("next").takeUnless { it.isBlank() || it == "null" }, primaryShelfIndex = 0,
                    sections = listOf(MusicSection("Tracks", (0 until array.length()).map { index ->
                        val row = array.getJSONObject(index)
                        MusicEntry(kind, row.getString("title"), row.getString("videoId"), entryId = row.getString("entryId"))
                    })))
            }
            override suspend fun track(videoId: String, playlistId: String?) = MusicTrack("track",
                (0..80).map { entry(it).queueItem()!! }, emptyList(), null)
            override suspend fun lyrics(track: String) = MusicLyrics("", null)
            override suspend fun related(track: String) = MusicPage()
            override suspend fun suggestions(query: String) = emptyList<String>()
            override suspend fun perform(key: String) = Unit
            override suspend fun filter(key: String): MusicPage = error("unused")
            override suspend fun search(query: String, kind: MusicKind?): MusicPage = error("unused")
            override suspend fun radio(videoId: String): MusicTrack = error("unused")
            override suspend fun nextQueue(cursor: String): MusicTrack = error("unused")
        }
        override fun close() { stop(); http.connectionPool.evictAll(); http.dispatcher.executorService.shutdown() }
    }
}
