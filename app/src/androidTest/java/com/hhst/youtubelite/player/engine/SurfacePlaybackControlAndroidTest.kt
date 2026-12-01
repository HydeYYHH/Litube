@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine
import android.os.Build.VERSION.SDK_INT
import android.view.Gravity.CENTER
import androidx.compose.ui.graphics.Color.Companion.Black

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.navigation.DisplayMotionRecording
import com.hhst.youtubelite.navigation.RecordingHeartbeat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import com.hhst.youtubelite.extractor.ExtractionTestActivity
import com.hhst.youtubelite.extractor.Stream
import com.hhst.youtubelite.navigation.awaitWindowFrame
import com.hhst.youtubelite.player.surface.MiniPlayerStore
import com.hhst.youtubelite.player.surface.MiniPlayerWindow
import com.hhst.youtubelite.ui.NavigationTransitions
import com.hhst.youtubelite.watch.WatchActivity
import com.hhst.youtubelite.watch.presentation.WatchPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.context.GlobalContext

/** A native SurfaceView and a standalone player: no player pages, gestures or output handoffs. */
@SdkSuppress(minSdkVersion = 28)
class SurfacePlaybackControlAndroidTest {
    @get:Rule val animations = SystemAnimationsRule()
    @Test fun defaultMedia3SurfaceRetainsSteadyPicture() = check(false)
    @Test fun appRenderersSurfaceRetainsSteadyPicture() = check(true)
    @Test fun productEngineOnNativeSurfaceRetainsSteadyPicture() = check(true, engineMode = true)
    @Test fun standaloneHlsOnNativeSurfaceRetainsSteadyPicture() = check(true, nativeHls = true)
    @Test fun productEngineOnFixedNativeSurfaceRetainsSteadyPicture() = check(true, engineMode = true, fixedSurface = true)
    @Test fun productEngineOnComposeSurfaceRetainsSteadyPicture() = check(true, engineMode = true, composeSurface = true)
    @Test fun productEngineOnLayeredComposeSurfaceRetainsSteadyPicture() = check(true, engineMode = true, composeSurface = true, layeredSurface = true)
    @Test fun fullWatchPlayerOnStableWindowRetainsSteadyPicture() = check(true, engineMode = true, fullPlayer = true)
    @Test fun windowHostEmbeddedRetainsSteadyPicture() = check(true, engineMode = true, fullPlayer = true, windowHost = true)
    @Test fun windowHostMiniRetainsSteadyPicture() = check(true, engineMode = true, fullPlayer = true, windowHost = true, windowMini = true)

    private fun check(appRenderers: Boolean, engineMode: Boolean = false, nativeHls: Boolean = false,
        fixedSurface: Boolean = false, composeSurface: Boolean = false, layeredSurface: Boolean = false,
        fullPlayer: Boolean = false, windowHost: Boolean = false, windowMini: Boolean = false) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val asset = File(app.cacheDir, "native-surface-control.ts")
        instrumentation.context.assets.open("player/quality-recovery/360.ts").use { input ->
            asset.outputStream().use(input::copyTo)
        }
        val fixture = if (engineMode || nativeHls) OfflineWatchFixture() else null
        val label = "surface-control-${when { windowHost && windowMini -> "host-mini"; windowHost -> "host-embedded"; fullPlayer -> "watchplayer"; layeredSurface -> "layered"; composeSurface -> "compose"; fixedSurface -> "fixed"; engineMode -> "engine"; nativeHls -> "hls"; appRenderers -> "app"; else -> "default" }}"
        ActivityScenario.launch<HomeActivity>(Intent(app, HomeActivity::class.java)
            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)).use { scenario ->
            lateinit var surface: SurfaceView
            lateinit var player: ExoPlayer
            val rendered = AtomicBoolean()
            scenario.onActivity { home ->
                surface = SurfaceView(home)
                if (fixedSurface || composeSurface) {
                    if (SDK_INT >= 34)
                        surface.setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT)
                    if (fixedSurface) surface.holder.setFixedSize(640, 360)
                }
                if (fullPlayer) {
                    val density = home.resources.displayMetrics.density
                    home.setContent {
                        if (windowHost) {
                            val state by fixture!!.model.uiState.collectAsState()
                            val store = GlobalContext.get()
                                .get<MiniPlayerStore>()
                            MiniPlayerWindow(
                                screenWidthDp = home.resources.configuration.screenWidthDp,
                                bottomInsetDp = 56, store = store, showStroke = state.controlsVisible,
                                onBackgroundTap = {}, mini = windowMini,
                                embeddedLeftDp = (30 / density).toInt(), embeddedTopDp = (400 / density).toInt(),
                                embeddedWidthDp = (1080 / density).toInt(), embeddedHeightDp = (608 / density).toInt(),
                            ) {
                                WatchPlayer(Modifier.fillMaxSize(), {},
                                    presentationState = state.copy(mini = windowMini),
                                    onSurfaceChanged = { if (it != null) surface = it })
                            }
                        } else WatchPlayer(
                            modifier = Modifier.offset((30 / density).dp, (400 / density).dp)
                                .size((1080 / density).dp, (608 / density).dp), onBack = {},
                            onSurfaceChanged = { if (it != null) surface = it })
                    }
                } else if (composeSurface) {
                    val density = home.resources.displayMetrics.density
                    home.setContent {
                        val state by fixture!!.engine.snapshot.collectAsState()
                        Box(Modifier.fillMaxSize().background(Black)) {
                            Box(Modifier.offset((30 / density).dp, (400 / density).dp)
                                .size((1080 / density).dp, (608 / density).dp).clipToBounds()) {
                             Box(if (layeredSurface) Modifier.fillMaxSize().graphicsLayer {
                                scaleX = 1f; scaleY = 1f; translationX = 0f; translationY = 0f
                             } else Modifier.fillMaxSize()) {
                              AndroidView(factory = { context -> AspectRatioFrameLayout(context).apply {
                                setAspectRatio(16f / 9f)
                                addView(surface, FrameLayout.LayoutParams(-1, -1, CENTER))
                            } }, update = { frame ->
                                if (state.videoWidth > 0 && state.videoHeight > 0) {
                                    surface.holder.setFixedSize(state.videoWidth, state.videoHeight)
                                    frame.setAspectRatio(state.videoWidth.toFloat() / state.videoHeight)
                                }
                              }, modifier = Modifier.fillMaxSize())
                             }
                            }
                        }
                    }
                } else home.setContentView(FrameLayout(home).apply {
                    setBackgroundColor(Color.BLACK)
                    addView(surface, FrameLayout.LayoutParams(1080, 608).apply { topMargin = 400; leftMargin = 30 })
                })
                if (engineMode) {
                    if (!fullPlayer) fixture!!.engine.setVideoSurface(surface)
                    fixture!!.model.openVideo(fixture.id)
                } else {
                 val factory = if (appRenderers) PlaybackRenderersFactory(home) else DefaultRenderersFactory(home)
                 player = ExoPlayer.Builder(home, factory).build().apply {
                    volume = 0f
                    repeatMode = Player.REPEAT_MODE_ONE
                    addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() { rendered.set(true) }
                    })
                    setVideoSurfaceView(surface)
                    val uri = if (nativeHls) {
                        val stream = fixture!!.javaClass.getDeclaredField("fixtureStream").apply { isAccessible = true }.get(fixture)
                            as Stream
                        android.net.Uri.parse(stream.hlsUrl)
                    } else android.net.Uri.fromFile(asset)
                    setMediaItem(MediaItem.fromUri(uri))
                    prepare(); play()
                 }
                }
            }
            try {
                val readyDeadline = SystemClock.uptimeMillis() + 10_000
                fun firstFrame() = if (engineMode) fixture!!.engine.snapshot.value.firstFrameRendered else rendered.get()
                while (!firstFrame() && SystemClock.uptimeMillis() < readyDeadline) SystemClock.sleep(25)
                assertTrue("The native control must render its first frame", firstFrame())
                recordSteadyPicture(label, surface)
            } finally {
                instrumentation.runOnMainSync { if (engineMode) fixture!!.engine.setVideoSurface(null) else player.release() }
                fixture?.close()
            }
        }
    }
    @Test fun actualWatchOnStableWindowRetainsSteadyPicture() {
        OfflineWatchFixture().use { fixture ->
            fixture.launch()
            fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
            recordSteadyPicture("surface-control-watch-activity", requireNotNull(fixture.surface()))
        }
    }

    @Test fun actualWatchFromDrawnHomeRetainsSteadyPicture() = watchFromHome("normal")
    @Test fun settledWatchFromHomeRetainsSteadyPicture() = watchFromHome("settled")
    @Test fun watchWithoutSourceBackdropRetainsSteadyPicture() = watchFromHome("no-backdrop")

    private fun watchFromHome(mode: String) {
        OfflineWatchFixture().use { fixture ->
            ActivityScenario.launch<HomeActivity>(Intent(fixture.app, HomeActivity::class.java)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)).use { scenario ->
                lateinit var home: HomeActivity
                scenario.onActivity { home = it }
                fixture.await { home.hasWindowFocus() }
                runBlocking { withContext(Dispatchers.Main) {
                    withTimeout(5000) { assertTrue(awaitWindowFrame(home.window.decorView)) }
                } }
                if (mode == "no-backdrop") {
                    val monitor = fixture.instrumentation.addMonitor(WatchActivity::class.java.name, null, false)
                    try {
                        fixture.instrumentation.runOnMainSync {
                            val intent = WatchActivity.intent(fixture.app, fixture.id)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            fixture.app.startActivity(intent, NavigationTransitions.openOptions(home, intent, null))
                        }
                        fixture.activity = requireNotNull(monitor.waitForActivityWithTimeout(10000)) as WatchActivity
                        assertEquals("The capture control must preserve the source task", home.taskId, fixture.activity.taskId)
                        fixture.instrumentation.runOnMainSync { fixture.model.openVideo(fixture.id) }
                    } finally { fixture.instrumentation.removeMonitor(monitor) }
                } else fixture.launch(source = home)
                fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
                if (mode == "settled") SystemClock.sleep(400)
                recordSteadyPicture("surface-control-watch-home-${mode}", requireNotNull(fixture.surface()))
            }
        }
    }

    @Test fun plainSecondWindowRetainsSteadyPicture() {
        OfflineWatchFixture().use { fixture ->
            ActivityScenario.launch<HomeActivity>(Intent(fixture.app, HomeActivity::class.java)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)).use { scenario ->
                lateinit var home: HomeActivity
                scenario.onActivity { home = it }
                fixture.await { home.hasWindowFocus() }
                val type = ExtractionTestActivity::class.java
                val monitor = fixture.instrumentation.addMonitor(type.name, null, false)
                var target: ExtractionTestActivity? = null
                var player: ExoPlayer? = null
                val rendered = AtomicBoolean()
                try {
                    fixture.instrumentation.runOnMainSync { home.startActivity(Intent(home, type)) }
                    target = requireNotNull(monitor.waitForActivityWithTimeout(10000)) as ExtractionTestActivity
                    val foreground = target
                    val file = File(fixture.app.cacheDir, "plain-second-window.ts")
                    fixture.instrumentation.context.assets.open("player/quality-recovery/360.ts").use { input -> file.outputStream().use(input::copyTo) }
                    fixture.instrumentation.runOnMainSync {
                        player = ExoPlayer.Builder(foreground).build().apply {
                            volume = 0f
                            addListener(object : Player.Listener { override fun onRenderedFirstFrame() { rendered.set(true) } })
                            setVideoSurfaceView(foreground.surface)
                            setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
                            prepare(); play()
                        }
                    }
                    fixture.await { rendered.get() }
                    recordSteadyPicture("surface-control-plain-second-window", foreground.surface)
                } finally {
                    fixture.instrumentation.removeMonitor(monitor)
                    fixture.instrumentation.runOnMainSync { player?.release(); target?.finish() }
                }
            }
        }
    }

    private fun recordSteadyPicture(label: String, surface: SurfaceView) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val rows = JSONArray()
        lateinit var movie: File
        RecordingHeartbeat().use { DisplayMotionRecording(label).use { recording ->
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (SystemClock.uptimeMillis() < deadline) {
                val bitmap = Bitmap.createBitmap(40, 24, Bitmap.Config.ARGB_8888)
                val done = CountDownLatch(1)
                var result = -1
                instrumentation.runOnMainSync {
                    PixelCopy.request(surface, bitmap, { result = it; done.countDown() }, Handler(Looper.getMainLooper()))
                }
                assertTrue(done.await(2, TimeUnit.SECONDS))
                var blue = 0
                for (y in 0 until 24) for (x in 0 until 40) {
                    val c = bitmap.getPixel(x, y)
                    if (Color.blue(c) > 100 && Color.blue(c) > maxOf(Color.red(c), Color.green(c)) + 80) blue++
                }
                rows.put(JSONObject().put("elapsedNs", SystemClock.elapsedRealtimeNanos())
                    .put("copyResult", result).put("bluePixels", blue).put("centerArgb", bitmap.getPixel(20, 12)))
                bitmap.recycle()
                SystemClock.sleep(50)
            }
            movie = recording.stop()
        } }
        val frames = JSONArray()
        var minimum = Int.MAX_VALUE
        DisplayMotionRecording.frames(movie) { index, timeUs, frame ->
            var blue = 0
            for (y in 2 until frame.height step 4) for (x in 2 until frame.width step 4) {
                val c = frame.getPixel(x, y)
                if (Color.blue(c) > 100 && Color.blue(c) > maxOf(Color.red(c), Color.green(c)) + 80) blue++
            }
            minimum = minOf(minimum, blue)
            frames.put(JSONArray().put(index).put(timeUs).put(blue))
        }
        File(app.filesDir, "$label.json").writeText(JSONObject().put("video", movie.absolutePath)
            .put("pixelCopies", rows).put("minimumArtworkSamples", minimum)
            .put("frameIndexTimeUsArtworkSamples", frames).toString())
        assertTrue("Steady native control picture must remain visible", minimum >= 128)
    }

}
