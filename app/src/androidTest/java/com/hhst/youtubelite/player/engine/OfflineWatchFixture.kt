@file:OptIn(UnstableApi::class)
package com.hhst.youtubelite.player.engine

import android.app.Activity
import android.content.Context

import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.Cache
import com.hhst.youtubelite.extractor.Extractor
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.extractor.Stream
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.watch.WatchActivity
import fi.iki.elonen.NanoHTTPD
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.koin.core.context.GlobalContext

internal class OfflineWatchFixture(val id: String = "menuTest001", refuseMedia: Boolean = false,
    videoAsset: String = "player/quality-recovery/360.ts",
    audioBitrates: List<Int> = emptyList(),
    onStreamRead: () -> Unit = {}) : Closeable {
    var mediaRefused = refuseMedia
    @Volatile var liveStream = false
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val app = instrumentation.targetContext
    val engine = GlobalContext.get().get<PlaybackApi>() as PlaybackEngine
    val model = GlobalContext.get().get<PlayerViewModel>()
    val prefs = GlobalContext.get().get<ExtensionManager>()
    val traffic = PlaybackTraffic(engine)
    private val queue = GlobalContext.get().get<QueueRepository>()
    private val oldQueue = queue.state.value
    private val oldPreferences = prefs.allPreferences()
    private val oldHapticStrength = prefs.hapticStrength()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val extractorField = engine.javaClass.getDeclaredField("extractor").apply { isAccessible = true }
    private val originalExtractor = extractorField.get(engine)
    private val audio = instrumentation.context.assets.open("player/audio-original/audio.ts").use { it.readBytes() }
    private val video = instrumentation.context.assets.open(videoAsset).use { it.readBytes() }
    private val progressiveAudio = audioBitrates.associateWith { bitrate ->
        instrumentation.context.assets.open("player/audio-quality/${bitrate / 1000}.m4a").use { it.readBytes() }
    }
    private val server = object : NanoHTTPD("127.0.0.1", 0) {
        override fun serve(session: IHTTPSession): Response = if (mediaRefused) {
            newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "Unavailable")
        } else when (session.uri) {
            "/audio.ts", "/video.ts" -> {
                val bytes = if (session.uri == "/audio.ts") audio else video
                newFixedLengthResponse(Response.Status.OK, "video/mp2t", bytes.inputStream(), bytes.size.toLong())
            }
            "/audio.mp4" -> progressiveAudio[session.parameters["bitrate"]?.firstOrNull()?.toIntOrNull()]?.let {
                newFixedLengthResponse(Response.Status.OK, "audio/mp4", it.inputStream(), it.size.toLong())
            } ?: newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Unavailable")
            "/master.m3u8" -> newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Original",DEFAULT=YES,AUTOSELECT=YES,URI="audio.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360,CODECS="avc1.42c01e,mp4a.40.2",AUDIO="audio"
                video.m3u8
            """.trimIndent())
            else -> newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", """
                #EXTM3U
                #EXT-X-TARGETDURATION:21
                #EXT-X-MEDIA-SEQUENCE:0
                ${List(30) { "#EXTINF:20.0,\n${if (session.uri == "/audio.m3u8") "audio.ts" else "video.ts"}" }.joinToString("\n#EXT-X-DISCONTINUITY\n")}
                ${if (liveStream) "" else "#EXT-X-ENDLIST"}
            """.trimIndent())
        }
    }
    lateinit var activity: WatchActivity
    private var scenario: ActivityScenario<WatchActivity>? = null
    val url get() = VideoId.watchUrl(id)
    private lateinit var fixtureStream: Stream
    private var originalAudioFormats: List<Format> = emptyList()

    fun audioRenditions(bitrates: Set<Int>) {
        fixtureStream.formats = originalAudioFormats.filter { it.bitrate in bitrates }
    }

    init {
        server.start()
        val baseUrl = "http://127.0.0.1:${server.listeningPort}"
        val stream = Stream().apply {
            hlsUrl = "$baseUrl/master.m3u8"
            formats = audioBitrates.map { bitrate ->
                Format(url = "$baseUrl/audio.mp4?bitrate=$bitrate", codec = "mp4a.40.2",
                    mimeType = "audio/mp4", audioOnly = true, bitrate = bitrate)
            }
        }
        fixtureStream = stream
        originalAudioFormats = stream.formats
        instrumentation.runOnMainSync {
            engine.stop()
            traffic.install()
            queue.clear(); queue.setEnabled(false)
            oldPreferences.keys.filter { it.startsWith("skip_") }.forEach { prefs.setEnabled(it, false) }
            prefs.setEnabled(PreferenceKeys.ENABLE_PIP, true)
            prefs.setEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER, true)
            // This fixture only advertises 360p; an unrelated remembered pin must not turn a surface/navigation regression into a quality failure.
            prefs.setEnabled(PreferenceKeys.REMEMBER_QUALITY, false)
            // UI fixtures reuse video IDs; unrelated navigation tests must not inherit another run's position.
            prefs.setEnabled(PreferenceKeys.REMEMBER_LAST_POSITION, false)
            prefs.setEnabled(PreferenceKeys.REMEMBER_MUSIC_POSITION, false)
            prefs.setEnabled(PreferenceKeys.REMEMBER_PODCAST_POSITION, false)
            prefs.setEnabled(PreferenceKeys.REMEMBER_PLAYBACK_SPEED, false)
            prefs.setEnabled(PreferenceKeys.REMEMBER_MUSIC_SPEED, false)
            prefs.setEnabled(PreferenceKeys.REMEMBER_PODCAST_SPEED, false)
            prefs.setEnabled(PreferenceKeys.REMEMBER_AUDIO_QUALITY, false)
            // A short stream ends mid-test on slow renderers; the finite HLS playlist above carries the same 600 seconds for the swipe/rotate flow.
            val cache = streamCache(stream, "Offline watch", 600, onStreamRead = onStreamRead)
            extractorField.set(engine, Extractor(object : Cache by cache {
                override fun getMetadata(videoId: String) = cache.getMetadata(videoId)?.apply { isLive = liveStream }
            }, scope))
        }
    }

    fun launch(expectFailure: Boolean = false, source: Activity? = null,
        startSeconds: Long? = null, awaitReady: Boolean = true, settleUi: () -> Unit = {}) {
        if (source == null) {
            val intent = WatchActivity.intent(app, id)
                .apply { startSeconds?.let { putExtra(WatchActivity.EXTRA_START_SECONDS, it) } }
            scenario = ActivityScenario.launch(intent)
            scenario!!.onActivity { activity = it }
        } else {
            val monitor = instrumentation.addMonitor(WatchActivity::class.java.name, null, false)
            try {
                instrumentation.runOnMainSync { source.startActivity(WatchActivity.intent(source, id)) }
                activity = requireNotNull(monitor.waitForActivityWithTimeout(10_000)) as WatchActivity
            } finally { instrumentation.removeMonitor(monitor) }
        }
        // Fixture mode gates off the activity's own openVideo block (no media runtime), so the fixture drives the same production openVideo entry point itself.
        instrumentation.runOnMainSync { model.openVideo(id, startSeconds) }
        settleUi()
        if (awaitReady) await { model.uiState.value.visible &&
            if (expectFailure) engine.snapshot.value.error != null else engine.snapshot.value.isPlaying && surface() != null }
    }

    /** Re-creates the hosted activity to exercise the savedInstanceState path. */
    fun recreate() {
        requireNotNull(scenario).recreate()
        scenario!!.onActivity { activity = it }
    }

    private val remoteResumeField by lazy {
        engine.javaClass.getDeclaredField("remoteResumePosition").apply { isAccessible = true }
    }
    private var originalRemoteResume: Any? = null
    private var remoteResumeOverridden = false

    /** Stubs the account resume loader; call [restoreRemoteResume] in finally. Enables REMEMBER_LAST_POSITION so the engine consults the stub. */
    fun stubRemoteResume(load: suspend (String) -> Long?) {
        if (!remoteResumeOverridden) originalRemoteResume = remoteResumeField.get(engine)
        remoteResumeOverridden = true
        instrumentation.runOnMainSync {
            prefs.setEnabled(PreferenceKeys.REMEMBER_LAST_POSITION, true)
            remoteResumeField.set(engine, load)
        }
    }

    fun restoreRemoteResume() {
        if (!remoteResumeOverridden) return
        instrumentation.runOnMainSync { remoteResumeField.set(engine, originalRemoteResume) }
        remoteResumeOverridden = false
        originalRemoteResume = null
    }

    fun await(message: String = "Offline condition failed", condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25_000
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync { ready = condition() }
            if (!ready) Thread.sleep(50)
        }
        val presentation = model.uiState.value
        assertTrue("$message: ${engine.snapshot.value}; " +
            "fullscreen=${presentation.fullscreen}, mini=${presentation.mini}, locked=${presentation.locked}, " +
            "visible=${presentation.visible}, orientation=${if (::activity.isInitialized) activity.resources.configuration.orientation else null}", ready)
    }

    fun surface(): SurfaceView? {
        fun find(view: View): SurfaceView? {
            if (view is SurfaceView && view.isShown) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        return find(activity.window.decorView)
    }

    override fun close() {
        restoreRemoteResume()
        instrumentation.runOnMainSync {
            model.onMiniClose(); engine.stop()
            if (::activity.isInitialized && !activity.isFinishing) activity.finishAndRemoveTask()
        }
        try { scenario?.close() } catch (_: Exception) {
            // Restore shared engine dependencies even if the host has already closed.
        } finally {
            instrumentation.runOnMainSync {
                extractorField.set(engine, originalExtractor)
                traffic.close()
                oldPreferences.forEach { (key, enabled) -> prefs.setEnabled(key, enabled) }
                prefs.setHapticStrength(oldHapticStrength)
                queue.clear(); oldQueue.items.forEach(queue::add); queue.setEnabled(oldQueue.enabled)
            }
            // Instrumentation can end the process after the last fixture; commit() drains async preference writes so settings cannot leak to the next run.
            check(app.getSharedPreferences("app_prefs", Context.MODE_PRIVATE).edit().commit())
            scope.cancel(); server.stop()
            traffic.awaitStopped()
        }
    }
}
