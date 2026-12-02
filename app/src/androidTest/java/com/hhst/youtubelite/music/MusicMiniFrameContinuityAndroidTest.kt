@file:OptIn(UnstableApi::class)
package com.hhst.youtubelite.music

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.geometry.Rect
import androidx.annotation.OptIn
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.filters.SdkSuppress
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.navigation.DisplayMotionRecording
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.navigation.RecordingHeartbeat
import com.hhst.youtubelite.navigation.PageMotionAnchor
import com.hhst.youtubelite.navigation.awaitWindowFrame
import com.hhst.youtubelite.ui.components.MainTabs
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Real clock, real artwork fetch, and real windows; no Compose test clock fast-forward. */
@SdkSuppress(minSdkVersion = 28)
class MusicMiniFrameContinuityAndroidTest {
    @get:Rule val animations = SystemAnimationsRule()

    @Test fun playingArtworkStaysVisibleThroughCollapseAndRestore() = checkArtwork(paused = false)
    @Test fun pausedArtworkStaysVisibleThroughCollapseAndRestore() = checkArtwork(paused = true)
    @Test fun browseSnapshotKeepsThePausedMiniVisible() = checkArtwork(paused = true, snapshotBeforeRestore = true)
    @Test fun playingMusicVideoStaysVisibleThroughHeldDragAndRestore() = checkArtwork(paused = false, videoMode = true)
    @Test fun pausedMusicVideoStaysVisibleThroughChevronAndRestore() = checkArtwork(paused = true, videoMode = true)
    @Test fun musicVideoFullscreenAndMiniRoundTripsKeepThePictureVisible() =
        checkArtwork(paused = false, videoMode = true, fullscreenRoundTrip = true)

    @Test fun heldArtworkCollapseDoesNotMoveTheBrowsePageAgain() =
        checkArtwork(paused = false, action = CollapseAction.HeldDrag)
    @Test fun musicVideoBackDoesNotMoveTheBrowsePageAgain() =
        checkArtwork(paused = false, videoMode = true, action = CollapseAction.Back)
    @Test fun artworkBackAfterTabReuseDoesNotReplayThePageTransition() =
        checkArtwork(paused = true, tabRoundTrip = true, action = CollapseAction.Back)
    @Test fun artworkChevronAfterTabReuseDoesNotReplayThePageTransition() =
        checkArtwork(paused = false, tabRoundTrip = true, action = CollapseAction.Chevron)
    @Test fun artworkHeldDragAfterTabReuseDoesNotReplayThePageTransition() =
        checkArtwork(paused = false, tabRoundTrip = true, action = CollapseAction.HeldDrag)
    @Test fun musicVideoBackAfterTabReuseDoesNotReplayThePageTransition() =
        checkArtwork(paused = false, videoMode = true, tabRoundTrip = true, action = CollapseAction.Back)
    @Test fun musicVideoChevronAfterTabReuseDoesNotReplayThePageTransition() =
        checkArtwork(paused = true, videoMode = true, tabRoundTrip = true, action = CollapseAction.Chevron)
    @Test fun musicVideoHeldDragAfterTabReuseDoesNotReplayThePageTransition() =
        checkArtwork(paused = false, videoMode = true, tabRoundTrip = true, action = CollapseAction.HeldDrag)

    @Test fun squareArtworkInsideAWideBitmapKeepsItsShapeThroughHeldDrag() =
        checkArtwork(paused = false, action = CollapseAction.HeldDrag, wideBitmap = true)
    @Test fun pausedSquareArtworkInsideAWideBitmapKeepsItsShapeThroughChevron() =
        checkArtwork(paused = true, action = CollapseAction.Chevron, wideBitmap = true)
    @Test fun pausedSquareArtworkInsideAWideBitmapKeepsItsShapeThroughBack() =
        checkArtwork(paused = true, action = CollapseAction.Back, wideBitmap = true)
    @Test fun videoThenSongDoesNotLeaveTheCoverInTheVideoDockShape() =
        checkArtwork(paused = false, action = CollapseAction.HeldDrag, wideBitmap = true, videoBeforeSong = true)
    @Test fun heldCoverShowsTheActualBrowsePageWithoutAPlayerPageGhost() =
        checkArtwork(paused = false, action = CollapseAction.HeldDrag, checkBackdrop = true)

    private fun awaitPresentedVideo(fixture: OfflineWatchFixture, activity: MusicPlayerActivity, label: String) {
        val observations = JSONArray()
        val deadline = SystemClock.elapsedRealtime() + 5_000
        var ready = false
        try {
            while (!ready && SystemClock.elapsedRealtime() < deadline) {
                val rect = IntArray(4)
                var focused = false
                fixture.instrumentation.runOnMainSync {
                    focused = activity.hasWindowFocus()
                    findSurface(activity.window.decorView)?.let { surface ->
                        surface.getLocationOnScreen(rect)
                        rect[2] = rect[0] + surface.width
                        rect[3] = rect[1] + surface.height
                    }
                }
                val screen = requireNotNull(fixture.instrumentation.uiAutomation.takeScreenshot())
                val capturedNs = SystemClock.elapsedRealtimeNanos()
                var blue = 0
                val png = try {
                    for (y in rect[1].coerceIn(0, screen.height) until rect[3].coerceIn(0, screen.height) step 4)
                        for (x in rect[0].coerceIn(0, screen.width) until rect[2].coerceIn(0, screen.width) step 4) {
                            val pixel = screen.getPixel(x, y)
                            if (Color.blue(pixel) > 100 && Color.blue(pixel) > maxOf(Color.red(pixel), Color.green(pixel)) + 80) blue++
                        }
                    ByteArrayOutputStream().use { output ->
                        check(screen.compress(Bitmap.CompressFormat.PNG, 100, output))
                        output.toByteArray()
                    }
                } finally { screen.recycle() }
                val name = "$label-before-recording-${observations.length()}.png"
                File(fixture.app.filesDir, name).writeBytes(png)
                val sha = MessageDigest.getInstance("SHA-256").digest(png)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                observations.put(JSONObject().put("file", name).put("sha256", sha).put("capturedNs", capturedNs)
                    .put("surfaceBounds", JSONArray(rect.toList())).put("focused", focused).put("blueSamples", blue))
                ready = focused && blue >= 128
                if (!ready) SystemClock.sleep(16)
            }
            assertTrue("The actual controlled video must be displayed before recording its later animation", ready)
        } finally {
            val name = "$label-before-recording.json"
            File(fixture.app.filesDir, name).writeText(JSONObject().put("ready", ready).put("observations", observations)
                .put("scope", "Precondition before animation recording only; all screenshots retained. No recorded frame omitted or pixel/gap threshold changed.").toString())
            fixture.instrumentation.sendStatus(2, Bundle().apply { putString("displayReadiness", name) })
        }
    }

    private enum class CollapseAction { Back, Chevron, HeldDrag }

    private fun checkArtwork(paused: Boolean, videoMode: Boolean = false, fullscreenRoundTrip: Boolean = false,
        snapshotBeforeRestore: Boolean = false, tabRoundTrip: Boolean = false, action: CollapseAction? = null,
        wideBitmap: Boolean = false, videoBeforeSong: Boolean = false, checkBackdrop: Boolean = false) {
        val image = Bitmap.createBitmap(if (wideBitmap) 128 else 64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val bytes = ByteArrayOutputStream().use { output ->
            image.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        image.recycle()
        val artworkUrl = "https://i.ytimg.com/vi/${if (paused) "coverPause1" else "coverPlay01"}/${if (wideBitmap) "wide" else "hqdefault"}.jpg"
        val imageClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Artwork fixture").body(bytes.toResponseBody()).build()
        }.build()
        runBlocking { requireNotNull(YoutubeThumbnail.load(artworkUrl, 1024, YoutubeThumbnail.version.value, imageClient)) }
        OfflineWatchFixture("musicTest01").use { fixture ->
            val sourceIntent = Intent(fixture.app, HomeActivity::class.java)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)
            ActivityScenario.launch<HomeActivity>(sourceIntent).use { source ->
                lateinit var home: HomeActivity
                lateinit var pageAnchor: PageMotionAnchor
                source.onActivity { home = it; pageAnchor = PageMotionAnchor.install(it) }
                fixture.await { home.hasWindowFocus() }
                runBlocking { withContext(Dispatchers.Main) {
                    withTimeout(5_000) { assertTrue(awaitWindowFrame(home.window.decorView)) }
                } }
                var music: MusicPlayerActivity? = null
                var trace: MusicFrameTrace? = null
                var windowTrace: MusicRestoreWindowTrace? = null
                var reusedTab: MusicActivity? = null
                fun openPlayer(action: () -> Unit): MusicPlayerActivity {
                    val monitor = fixture.instrumentation.addMonitor(MusicPlayerActivity::class.java.name, null, false)
                    try {
                        fixture.instrumentation.runOnMainSync(action)
                        return requireNotNull(monitor.waitForActivityWithTimeout(10_000)) as MusicPlayerActivity
                    } finally { fixture.instrumentation.removeMonitor(monitor) }
                }
                try {
                    if (tabRoundTrip) {
                        val monitor = fixture.instrumentation.addMonitor(MusicActivity::class.java.name, null, false)
                        try {
                            fixture.instrumentation.runOnMainSync {
                                home.startActivity(requireNotNull(MainTabs.intent(home, MainTab.Music, false))
                                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true))
                            }
                            reusedTab = requireNotNull(monitor.waitForActivityWithTimeout(10_000)) as MusicActivity
                            fixture.await { reusedTab!!.hasWindowFocus() }
                            fixture.instrumentation.runOnMainSync {
                                reusedTab!!.startActivity(requireNotNull(MainTabs.intent(reusedTab!!, MainTab.Home, false))
                                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true))
                            }
                            fixture.await { home.hasWindowFocus() }
                            SystemClock.sleep(350)
                        } finally { fixture.instrumentation.removeMonitor(monitor) }
                    }
                    music = openPlayer {
                        home.startActivity(MusicPlayerActivity.intent(home)
                            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true))
                    }
                    val entry = MusicEntry(MusicKind.SONG, "Artwork continuity", fixture.id, artwork = artworkUrl)
                        .queueItem("artwork")!!
                    fixture.instrumentation.runOnMainSync {
                        // This fixture's cover cases require Song, even after a prior Video test.
                        fixture.model.onMusicVideoView(false)
                        fixture.model.startPlaylist(listOf(entry))
                    }
                    fixture.await { fixture.engine.snapshot.value.isPlaying &&
                        WatchTransition.musicCover(fixture.id, artworkUrl) != null }
                    val label = "music-${if (snapshotBeforeRestore) "backdrop-" else ""}${if (videoMode) "video-" else ""}${if (fullscreenRoundTrip) "fullscreen-" else ""}mini-${if (paused) "paused" else "playing"}${if (tabRoundTrip) "-reused" else ""}${action?.let { "-${it.name.lowercase()}" }.orEmpty()}${if (wideBitmap) "-wide" else ""}${if (videoBeforeSong) "-from-video" else ""}${if (checkBackdrop) "-reveal" else ""}"
                    if (InstrumentationRegistry.getArguments().getString("traceMusicFrames") == "1") {
                        windowTrace = MusicRestoreWindowTrace(fixture, label)
                    }
                    if (videoMode && InstrumentationRegistry.getArguments().getString("traceMusicFrames") == "1") {
                        trace = MusicFrameTrace(fixture, label)
                    }
                    if (videoMode) {
                        trace?.mark("enable-video")
                        fixture.instrumentation.runOnMainSync { fixture.model.onMusicVideoView(true) }
                        fixture.await { findSurface(music!!.window.decorView)?.let(fixture.model::hasRenderedFrame) == true }
                        trace?.mark("rendered-claim-ready")
                    }
                    if (videoBeforeSong) {
                        fixture.instrumentation.runOnMainSync { fixture.model.onMusicVideoView(true) }
                        fixture.await { findSurface(music!!.window.decorView)?.let(fixture.model::hasRenderedFrame) == true }
                        fixture.instrumentation.runOnMainSync { fixture.model.onMusicVideoView(false) }
                        fixture.await { !fixture.model.uiState.value.musicVideoView &&
                            findSemantics(music!!.window.decorView) { it.config.getOrNull(SemanticsProperties.TestTag) == "music-cover-artwork" } != null }
                        SystemClock.sleep(400)
                    }
                    assertEquals("Recording must exercise the requested Song/Video presentation", videoMode,
                        fixture.model.uiState.value.musicVideoView)
                    val prepares = fixture.engine.mediaPrepareCount
                    val diagnose = InstrumentationRegistry.getArguments().getString("diagnoseMusicFrames") == "1"
                    val probes = JSONArray()
                    fun probe(phase: String) {
                        if (!diagnose || !videoMode) return
                        val payload = JSONObject().put("phase", phase).put("elapsedMs", SystemClock.elapsedRealtime())
                        val bitmap = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
                        val copied = CountDownLatch(1)
                        fixture.instrumentation.runOnMainSync {
                            val surface = requireNotNull(findSurface(music!!.window.decorView))
                            val location = IntArray(2).also(surface::getLocationOnScreen)
                            payload.put("firstFrameRendered", fixture.engine.snapshot.value.firstFrameRendered)
                                .put("isPlaying", fixture.engine.snapshot.value.isPlaying)
                                .put("outputGeneration", fixture.engine.videoOutputGeneration)
                                .put("valid", surface.holder.surface.isValid)
                                .put("windowFocus", music!!.hasWindowFocus())
                                .put("surfaceBounds", JSONArray(listOf(location[0], location[1], surface.width, surface.height)))
                            PixelCopy.request(surface, bitmap, { result -> payload.put("pixelCopyResult", result); copied.countDown() }, Handler(Looper.getMainLooper()))
                        }
                        assertTrue(copied.await(3, TimeUnit.SECONDS))
                        var blue = 0
                        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                            val color = bitmap.getPixel(x, y)
                            if (Color.blue(color) > 100 && Color.blue(color) > maxOf(Color.red(color), Color.green(color)) + 80) blue++
                        }
                        payload.put("surfaceBluePixels", blue)
                        File(fixture.app.filesDir, "$label-$phase-surface.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        bitmap.recycle()
                        fixture.instrumentation.uiAutomation.takeScreenshot()?.let { screen ->
                            File(fixture.app.filesDir, "$label-$phase-display.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            screen.recycle()
                        }
                        probes.put(payload)
                        File(fixture.app.filesDir, "$label-probes.json").writeText(probes.toString())
                    }
                    probe("before-pause")
                    if (paused) {
                        fixture.instrumentation.runOnMainSync { fixture.model.onPlayPause() }
                        fixture.await { !fixture.engine.snapshot.value.isPlaying }
                        SystemClock.sleep(500)
                    }
                    probe("before-recording")
                    if (videoMode) awaitPresentedVideo(fixture, music!!, label)
                    lateinit var video: File
                    RecordingHeartbeat().use { DisplayMotionRecording(label).use { recording ->
                        trace?.mark("recorder-created")
                        SystemClock.sleep(500)
                        probe("recording-start")
                        if (fullscreenRoundTrip) for (full in listOf(true, false)) {
                            val surface = findSurface(music!!.window.decorView)
                            val switches = fixture.engine.surfaceSwitchCount
                            fixture.instrumentation.runOnMainSync { fixture.model.setFullscreenManual(full) }
                            fixture.await { fixture.model.uiState.value.fullscreen == full &&
                                findSurface(music!!.window.decorView)?.let(fixture.model::hasRenderedFrame) == true }
                            SystemClock.sleep(350)
                            assertSame("Fullscreen must resize its existing music video surface", surface, findSurface(music!!.window.decorView))
                            assertEquals(switches, fixture.engine.surfaceSwitchCount)
                        }
                        trace?.mark("minimize-action")
                        when (action ?: if (videoMode && !paused) CollapseAction.HeldDrag else if (paused && !videoMode) CollapseAction.Back else CollapseAction.Chevron) {
                            CollapseAction.HeldDrag -> holdAndDrag(fixture, music!!, checkBackdrop)
                            CollapseAction.Back -> fixture.instrumentation.runOnMainSync { music!!.onBackPressedDispatcher.onBackPressed() }
                            CollapseAction.Chevron -> tapChevron(fixture, music!!)
                        }
                        fixture.await { fixture.model.uiState.value.mini && home.hasWindowFocus() }
                        trace?.mark("mini-focused")
                        SystemClock.sleep(500)
                        if (wideBitmap) {
                            var bounds = Rect.Zero
                            fixture.instrumentation.runOnMainSync {
                                bounds = requireNotNull(findSemantics(home.window.decorView) {
                                    it.config.getOrNull(SemanticsProperties.TestTag) == "music-mini"
                                }).boundsInWindow
                            }
                            File(fixture.app.filesDir, "$label-square-mini.json").writeText(JSONObject()
                                .put("width", bounds.width).put("height", bounds.height).put("encodedRatio", 2)
                                .put("videoBeforeSong", videoBeforeSong).toString())
                            fixture.instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                                try { File(fixture.app.filesDir, "$label-square-mini.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                                finally { bitmap.recycle() }
                            }
                            assertEquals("Mini must preserve the square rendered cover, independently of encoded bitmap ratio", bounds.width, bounds.height, 2f)
                        }
                        if (snapshotBeforeRestore) {
                            fixture.instrumentation.runOnMainSync {
                                WatchTransition.prepare(home.window.decorView, fixture.id, Intent())
                            }
                            SystemClock.sleep(3_000)
                        }
                        trace?.mark("restore-action")
                        music = openPlayer { fixture.model.onMiniRestore() }
                        fixture.await { !fixture.model.uiState.value.mini && music!!.hasWindowFocus() }
                        trace?.mark("restored-focused")
                        SystemClock.sleep(700)
                        video = recording.stop()
                    } }
                    if (!DisplayMotionRecording.deferAnalysis(video, label, if (videoMode) "blue" else "green", pageAnchor.screenWidth)) {
                        var count = 0
                        var minimum = Int.MAX_VALUE
                        val samples = JSONArray()
                        DisplayMotionRecording.frames(video) { index, timeUs, frame ->
                            pageAnchor.inspect(index, timeUs, frame)
                            var green = 0
                            for (y in 2 until frame.height step 4) for (x in 2 until frame.width step 4) {
                                val color = frame.getPixel(x, y)
                                if (if (videoMode) Color.blue(color) > 100 && Color.blue(color) > maxOf(Color.red(color), Color.green(color)) + 80
                                    else Color.green(color) > 100 && Color.green(color) > maxOf(Color.red(color), Color.blue(color)) + 80)
                                    green++
                            }
                            minimum = minOf(minimum, green)
                            samples.put(JSONArray().put(index).put(timeUs).put(green))
                            count++
                        }
                        File(fixture.app.filesDir, "$label.json").writeText(JSONObject()
                            .put("video", video.absolutePath).put("frames", count).put("minimumArtworkSamples", minimum)
                            .put("frameIndexTimeUsArtworkSamples", samples).toString())
                        assertTrue("Record every phase of the artwork handoff: $video frames=$count", count >= 10)
                        pageAnchor.assertStationary(label)
                        assertTrue("Artwork must survive every recorded frame: $video minimum=$minimum", minimum >= 128)
                    }
                    assertEquals(prepares, fixture.engine.mediaPrepareCount)
                    assertEquals(!paused, fixture.engine.snapshot.value.isPlaying)
                } finally {
                    trace?.close()
                    windowTrace?.close()
                    fixture.instrumentation.runOnMainSync {
                        music?.takeUnless { it.isDestroyed }?.finish()
                        reusedTab?.takeUnless { it.isDestroyed || it.isFinishing }?.finish()
                    }
                }
            }
        }
    }

    private fun findSurface(view: View): SurfaceView? {
        if (view is SurfaceView && view.isShown) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findSurface(view.getChildAt(index))?.let { return it }
        return null
    }

    private fun holdAndDrag(fixture: OfflineWatchFixture, activity: MusicPlayerActivity, checkBackdrop: Boolean = false) {
        var center = Offset.Zero
        fixture.instrumentation.runOnMainSync {
            center = requireNotNull(findSemantics(activity.window.decorView) {
                it.config.getOrNull(SemanticsProperties.TestTag) == "music-media-stage"
            }).boundsInWindow.center
        }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try { fixture.instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, center.x, center.y)
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 150L)
        val travel = (if (checkBackdrop) 200f else 100f) * activity.resources.displayMetrics.density
        val reveal = mutableListOf<Double>()
        try {
            repeat(15) { step ->
                send(MotionEvent.ACTION_MOVE, center.x + 100f * (step + 1) / 15f, center.y + travel * (step + 1) / 15f)
                SystemClock.sleep(16)
                if (checkBackdrop && step in listOf(4, 14)) {
                    SystemClock.sleep(150)
                    val bitmap = requireNotNull(fixture.instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val scores = mutableListOf<Int>()
                        for (y in 0 until bitmap.height / 4) for (x in 18 until 50) {
                            val p = bitmap.getPixel(x, y)
                            scores += (Color.red(p) + Color.blue(p)) / 2 - Color.green(p)
                        }
                        reveal += scores.sortedDescending().take(64).average()
                        File(fixture.app.filesDir, "music-held-backdrop-$step.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    } finally { bitmap.recycle() }
                }
            }
        } finally {
            send(MotionEvent.ACTION_UP, center.x + 100f, center.y + travel)
        }
        if (checkBackdrop) {
            File(fixture.app.filesDir, "music-held-backdrop.json").writeText(JSONObject()
                .put("magentaMarkerContrast", JSONArray(reveal)).put("fingerStillDownDuringScreenshots", true)
                .put("source", "PageMotionAnchor on actual Home window").toString())
            assertEquals(2, reveal.size)
            assertTrue("The actual browse page must be fully visible throughout the drag", reveal.all { it >= 180 })
            assertTrue("The old player page must not fade over the browse page", kotlin.math.abs(reveal.last() - reveal.first()) <= 15)
        }
    }

    private fun findSemantics(view: View, predicate: (SemanticsNode) -> Boolean): SemanticsNode? {
        fun match(node: SemanticsNode): SemanticsNode? = if (predicate(node)) node else node.children.firstNotNullOfOrNull(::match)
        val owner = runCatching { view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner }.getOrNull()
        owner?.let { match(it.rootSemanticsNode) }?.let { return it }
        if (view is ViewGroup) for (index in 0 until view.childCount) findSemantics(view.getChildAt(index), predicate)?.let { return it }
        return null
    }

    private fun tapChevron(fixture: OfflineWatchFixture, activity: MusicPlayerActivity) {
        val description = activity.getString(R.string.a11y_back)
        fun findNode(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true) node
            else node.children.firstNotNullOfOrNull(::findNode)
        fun find(view: View): SemanticsNode? {
            val owner = runCatching { view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner }.getOrNull()
            owner?.let { findNode(it.rootSemanticsNode) }?.let { return it }
            if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
            return null
        }
        var point = Offset.Zero
        fixture.instrumentation.runOnMainSync { point = requireNotNull(find(activity.window.decorView)).boundsInWindow.center }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
            try { fixture.instrumentation.sendPointerSync(event) } finally { event.recycle() }
            SystemClock.sleep(40)
        }
    }
}
