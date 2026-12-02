@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine

import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.MusicActivity
import com.hhst.youtubelite.music.MusicFrameTrace
import com.hhst.youtubelite.navigation.DisplayMotionRecording
import com.hhst.youtubelite.navigation.PageMotionAnchor
import com.hhst.youtubelite.navigation.RecordingHeartbeat
import com.hhst.youtubelite.navigation.awaitWindowFrame
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.MainTabs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** The dock operation must not be followed by another animation of the whole browse window. */
@SdkSuppress(minSdkVersion = 28)
class WatchMiniPageMotionAndroidTest {
    @get:Rule val animations = SystemAnimationsRule()
    @Test fun backKeepsTheBrowsePageStationary() = check(Action.Back, false)
    @Test fun chevronKeepsTheBrowsePageStationary() = check(Action.Chevron, false)
    @Test fun directDragKeepsTheBrowsePageStationary() = check(Action.DirectDrag, false)
    @Test fun backAfterTabReuseKeepsTheBrowsePageStationary() = check(Action.Back, true)
    @Test fun chevronAfterTabReuseKeepsTheBrowsePageStationary() = check(Action.Chevron, true)
    @Test fun directDragAfterTabReuseKeepsTheBrowsePageStationary() = check(Action.DirectDrag, true)

    private enum class Action { Back, Chevron, DirectDrag }

    private fun check(action: Action, reused: Boolean) {
        OfflineWatchFixture().use { fixture ->
            val sourceIntent = Intent(fixture.app, HomeActivity::class.java)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)
            ActivityScenario.launch<HomeActivity>(sourceIntent).use { scenario ->
                lateinit var home: HomeActivity
                lateinit var page: PageMotionAnchor
                scenario.onActivity { home = it; page = PageMotionAnchor.install(it) }
                // A user opens the player from an already drawn, interactive browse page.
                fixture.await { home.hasWindowFocus() }
                runBlocking { withContext(Dispatchers.Main) {
                    withTimeout(5_000) { assertTrue(awaitWindowFrame(home.window.decorView)) }
                } }
                var tab: MusicActivity? = null
                try {
                    if (reused) {
                        val monitor = fixture.instrumentation.addMonitor(MusicActivity::class.java.name, null, false)
                        try {
                            fixture.instrumentation.runOnMainSync {
                                home.startActivity(requireNotNull(MainTabs.intent(home, MainTab.Music, false))
                                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true))
                            }
                            tab = requireNotNull(monitor.waitForActivityWithTimeout(10_000)) as MusicActivity
                            fixture.await { tab!!.hasWindowFocus() }
                            fixture.instrumentation.runOnMainSync {
                                tab!!.startActivity(requireNotNull(MainTabs.intent(tab!!, MainTab.Home, false))
                                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true))
                            }
                            fixture.await { home.hasWindowFocus() }
                            SystemClock.sleep(350)
                        } finally { fixture.instrumentation.removeMonitor(monitor) }
                    }
                    fixture.launch(source = home)
                    fixture.await { fixture.engine.snapshot.value.isPlaying &&
                        fixture.surface()?.let(fixture.model::hasRenderedFrame) == true }
                    val prepares = fixture.engine.mediaPrepareCount
                    val label = "watch-mini-${action.name.lowercase()}-${if (reused) "reused" else "first"}"
                    val trace = if (InstrumentationRegistry.getArguments().getString("traceMusicFrames") == "1")
                        MusicFrameTrace(fixture, label) else null
                    lateinit var video: File
                    try { RecordingHeartbeat().use { DisplayMotionRecording(label).use { recording ->
                        trace?.mark("recordingStarted")
                        SystemClock.sleep(500)
                        trace?.mark("collapseRequested")
                        when (action) {
                            Action.Back -> fixture.instrumentation.runOnMainSync {
                                fixture.activity.onBackPressedDispatcher.onBackPressed()
                            }
                            Action.Chevron -> {
                                fixture.instrumentation.runOnMainSync {
                                    if (!fixture.model.uiState.value.controlsVisible) fixture.model.onToggleControls()
                                }
                                tapBack(fixture)
                            }
                            Action.DirectDrag -> drag(fixture)
                        }
                        fixture.await { fixture.model.uiState.value.mini && home.hasWindowFocus() && fixture.activity.isDestroyed }
                        runBlocking { withContext(Dispatchers.Main) {
                            withTimeout(5_000) { assertTrue(awaitWindowFrame(home.window.decorView)) }
                        } }
                        trace?.mark("miniFocused")
                        SystemClock.sleep(700)
                        video = recording.stop()
                        trace?.mark("recordingStopped")
                    } } } finally { trace?.close() }
                    if (!DisplayMotionRecording.deferAnalysis(video, label, "blue", page.screenWidth)) {
                        val frames = JSONArray()
                        var minimum = Int.MAX_VALUE
                        DisplayMotionRecording.frames(video) { index, timeUs, frame ->
                            page.inspect(index, timeUs, frame)
                            var blue = 0
                            for (y in 2 until frame.height step 4) for (x in 2 until frame.width step 4) {
                                val color = frame.getPixel(x, y)
                                if (Color.blue(color) > 100 && Color.blue(color) > maxOf(Color.red(color), Color.green(color)) + 80) blue++
                            }
                            minimum = minOf(minimum, blue)
                            frames.put(JSONArray().put(index).put(timeUs).put(blue))
                        }
                        File(fixture.app.filesDir, "$label.json").writeText(JSONObject().put("video", video.absolutePath)
                            .put("frames", frames.length()).put("minimumArtworkSamples", minimum)
                            .put("frameIndexTimeUsArtworkSamples", frames).toString())
                        page.assertStationary(label)
                        assertTrue("The live picture must survive the page handoff", minimum >= 128)
                    }
                    assertEquals(prepares, fixture.engine.mediaPrepareCount)
                    fixture.await("Playback must continue after docking") { fixture.engine.snapshot.value.isPlaying }
                } finally {
                    fixture.instrumentation.runOnMainSync { tab?.takeUnless { it.isDestroyed || it.isFinishing }?.finish() }
                }
            }
        }
    }

    private fun drag(fixture: OfflineWatchFixture) {
        var x = 0f
        var y = 0f
        fixture.instrumentation.runOnMainSync {
            val surface = requireNotNull(fixture.surface())
            val position = IntArray(2).also(surface::getLocationOnScreen)
            x = position[0] + surface.width / 2f
            // Stay inside the center gesture zone without pressing the central play button.
            y = position[1] + surface.height * .28f
        }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, dx: Float, dy: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x + dx, y + dy, 0)
            try { fixture.instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0f, 0f)
        repeat(15) { index ->
            send(MotionEvent.ACTION_MOVE, 240f * (index + 1) / 15, 600f * (index + 1) / 15)
            SystemClock.sleep(16)
        }
        send(MotionEvent.ACTION_UP, 240f, 600f)
    }

    private fun tapBack(fixture: OfflineWatchFixture) {
        val description = fixture.activity.getString(R.string.navigate_back)
        fun find(view: View): Rect? {
            if (view is RootForTest) {
                view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).firstOrNull {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true &&
                        it.config.contains(SemanticsActions.OnClick) && !it.boundsInRoot.isEmpty
                }?.let { node ->
                    val location = IntArray(2).also(view::getLocationOnScreen)
                    val bounds = node.boundsInRoot
                    return Rect(bounds.left.toInt() + location[0], bounds.top.toInt() + location[1],
                        bounds.right.toInt() + location[0], bounds.bottom.toInt() + location[1])
                }
            }
            if (view is ViewGroup) for (index in 0 until view.childCount)
                find(view.getChildAt(index))?.let { return it }
            return null
        }
        var bounds: Rect? = null
        val deadline = SystemClock.uptimeMillis() + 3_000
        while (bounds == null && SystemClock.uptimeMillis() < deadline) {
            fixture.instrumentation.runOnMainSync { bounds = find(fixture.activity.window.decorView) }
            if (bounds == null) SystemClock.sleep(50)
        }
        val target = requireNotNull(bounds) { "The visible player back button must be reachable" }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, target.exactCenterX(), target.exactCenterY(), 0)
            try { fixture.instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
    }
}
