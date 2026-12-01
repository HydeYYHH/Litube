package com.hhst.youtubelite.navigation

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.View
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.core.AppLocale
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.MusicActivity
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Uses real Home/Music windows. Foreground markers make compositor movement measurable. */
@SdkSuppress(minSdkVersion = 28)
class BottomTabMotionAndroidTest {
    @get:Rule val animations = SystemAnimationsRule()
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private data class Frame(val at: Long, val red: List<Int>, val blue: List<Int>)

    @Test fun firstAndReusedBottomTabsSlideInTheNavigationDirection() = checkBottomTabs(rtl = false)

    @Test fun rtlBottomTabsMirrorFirstAndReusedDirections() = checkBottomTabs(rtl = true)

    private fun checkBottomTabs(rtl: Boolean) {
        val context = instrumentation.targetContext
        val oldLocale = AppLocale.tag(context)
        instrumentation.runOnMainSync { AppLocale.apply(context, if (rtl) "ar" else "en") }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val music = AtomicReference<MusicActivity?>()
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (stage == Stage.CREATED) when (activity) {
                is HomeActivity -> activity.window.decorView.foreground = ColorDrawable(Color.RED)
                is MusicActivity -> {
                    activity.window.decorView.foreground = ColorDrawable(Color.BLUE)
                    music.set(activity)
                }
            }
        }
        val report = JSONArray()
        instrumentation.runOnMainSync { monitor.addLifecycleCallback(callback) }
        try {
            val intent = Intent(instrumentation.targetContext, HomeActivity::class.java)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
            ActivityScenario.launch<HomeActivity>(intent).use { source ->
                lateinit var home: HomeActivity
                source.onActivity {
                    home = it
                    assertEquals("The host must use the requested layout direction",
                        if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR,
                        it.resources.configuration.layoutDirection)
                }
                sample(report, "first-home-music", forward = !rtl, incomingBlue = true,
                    focused = { music.get()?.hasWindowFocus() == true }) {
                    compose.onNodeWithTag("nav-Music").performClick()
                }
                sample(report, "music-home", forward = rtl, incomingBlue = false,
                    focused = home::hasWindowFocus) {
                    compose.onNodeWithTag("music-nav-Home").performClick()
                }
                sample(report, "reused-home-music", forward = !rtl, incomingBlue = true,
                    focused = { music.get()?.hasWindowFocus() == true }) {
                    compose.onNodeWithTag("nav-Music").performClick()
                }
                instrumentation.runOnMainSync {
                    home.window.decorView.foreground = null
                    music.get()?.let { it.window.decorView.foreground = null; it.finish() }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                monitor.removeLifecycleCallback(callback)
                music.get()?.takeUnless(Activity::isDestroyed)?.let {
                    it.window.decorView.foreground = null
                    it.finish()
                }
            }
            File(context.filesDir, "bottom-tab-motion${if (rtl) "-rtl" else ""}.json").writeText(report.toString())
            instrumentation.runOnMainSync { AppLocale.apply(context, oldLocale) }
        }
    }

    private fun sample(report: JSONArray, name: String, forward: Boolean, incomingBlue: Boolean,
                       focused: () -> Boolean, action: () -> Unit) {
        val frames = mutableListOf<Frame>()
        val recording = DisplayMotionRecording(name)
        lateinit var video: File
        recording.use {
            SystemClock.sleep(500)
            action()
            compose.waitUntil(20_000) {
                val composed = compose.onAllNodesWithTag(if (incomingBlue) "music-nav-Home" else "nav-Music")
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                composed && focused()
            }
            SystemClock.sleep(500)
            video = recording.stop()
        }
        DisplayMotionRecording.frames(video) { _, timeUs, bitmap ->
                    val red = mutableListOf<Int>()
                    val blue = mutableListOf<Int>()
                    val y = bitmap.height / 2
                    for (x in 0 until bitmap.width) {
                        val color = bitmap.getPixel(x, y)
                        if (Color.red(color) > 180 && Color.green(color) < 60 && Color.blue(color) < 60) red += x
                        if (Color.blue(color) > 180 && Color.green(color) < 60 && Color.red(color) < 60) blue += x
                    }
                    frames += Frame(timeUs / 1_000, red, blue)
        }
        val mixed = frames.filter { it.red.size >= 3 && it.blue.size >= 3 }
        val rows = JSONArray()
        frames.forEach { rows.put(JSONObject().put("atMs", it.at).put("red", it.red.size).put("blue", it.blue.size)) }
        report.put(JSONObject().put("path", name).put("video", video.absolutePath)
            .put("frames", rows).put("mixedFrames", mixed.size)
            .put("mixedDurationMs", mixed.lastOrNull()?.at?.minus(mixed.first().at) ?: 0))
        assertTrue("$name must expose moving intermediate frames", mixed.isNotEmpty())
        mixed.forEach { frame ->
            val incoming = if (incomingBlue) frame.blue.average() else frame.red.average()
            val outgoing = if (incomingBlue) frame.red.average() else frame.blue.average()
            assertTrue("$name moved in the wrong direction", if (forward) incoming > outgoing else incoming < outgoing)
        }
        val incomingCounts = frames.map { if (incomingBlue) it.blue.size else it.red.size }
        assertTrue("$name must finish on the incoming page", incomingCounts.last() >= 300)
    }
}
