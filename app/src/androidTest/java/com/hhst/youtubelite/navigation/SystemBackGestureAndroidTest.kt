package com.hhst.youtubelite.navigation

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.matcher.RootMatchers.withDecorView
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.ui.NativeActivity
import com.hhst.youtubelite.ui.design.readMotionScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.hamcrest.Matcher
import org.hamcrest.CoreMatchers.sameInstance
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

@SdkSuppress(minSdkVersion = 35)
class SystemBackGestureAndroidTest {
    @get:Rule val systemAnimations = SystemAnimationsRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private var runName = "detail"
    private var stage = 0
    private var lastScreenshot: Bitmap? = null
    private var lastColorCounts = 0 to 0
    private val gestureTimings = mutableListOf<GestureTiming>()

    @Test fun detailBackUsesSystemPreviewWithoutASecondAppCloseAnimation() = verifyBack(tab = false)

    @Test fun tabBackUsesSystemPreviewWithoutASecondAppCloseAnimation() = verifyBack(tab = true)

    private fun verifyBack(tab: Boolean) {
        runName = if (tab) "tab" else "detail"
        assertTrue("This visual regression requires system animations", readMotionScale(context.contentResolver) > 0f)
        assertTrue("This visual regression requires window animations",
            Settings.Global.getFloat(context.contentResolver, Settings.Global.WINDOW_ANIMATION_SCALE, 1f) > 0f)
        assertTrue("This visual regression requires activity transitions",
            Settings.Global.getFloat(context.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) > 0f)
        val monitor = instrumentation.addMonitor(SystemBackDetailActivity::class.java.name, null, false)
        var detail: SystemBackDetailActivity? = null
        try {
            ActivityScenario.launch<SystemBackSourceActivity>(Intent(context, SystemBackSourceActivity::class.java)).use { scenario ->
                lateinit var source: SystemBackSourceActivity
                scenario.onActivity {
                    source = it
                    // Simulate an override left by an earlier navigation policy; the real onResume must clear it when this window returns to the foreground.
                    it.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE,
                        R.anim.navigation_detail_return, R.anim.navigation_detail_close)
                    it.startActivity(Intent(it, SystemBackDetailActivity::class.java)
                        .putExtra(NativeActivity.EXTRA_TAB_NAVIGATION, tab))
                }
                val top = monitor.waitForActivityWithTimeout(5_000) as? SystemBackDetailActivity
                    ?: error("The second native activity did not launch")
                detail = top
                await("The detail page must be resumed and drawn") {
                    onMain { top.lifecycle.currentState == Lifecycle.State.RESUMED && top.hasWindowFocus() } &&
                        screenshotHas(detail = true, source = false)
                }
                onMain {
                    assertFalse("Ordinary pages must release Back to Android", top.onBackPressedDispatcher.hasEnabledCallbacks())
                    assertNull("A custom CLOSE would append an animation after predictive commit", top.closeOverride)
                    assertTrue("Creation/resume must clear old CLOSE overrides", top.closeClears > 0)
                }

                val decor = onMain { top.window.decorView }
                edgeDrag(decor).use { gesture ->
                    await("Predictive Back must reveal both real activity windows before release") {
                        screenshotHas(detail = true, source = true)
                    }
                    onMain { assertFalse("A preview must not finish the page", top.isFinishing) }
                    gesture.cancel()
                }
                await("Cancelling Back must restore the original detail activity") {
                    onMain { !top.isFinishing && top.lifecycle.currentState == Lifecycle.State.RESUMED && top.hasWindowFocus() } &&
                        screenshotHas(detail = true, source = false)
                }

                edgeDrag(decor).use { gesture ->
                    await("The next gesture must still use the system preview") {
                        screenshotHas(detail = true, source = true)
                    }
                    gesture.commit()
                }
                await("Committing Back must return to the original source window") {
                    onMain { top.isDestroyed && source.lifecycle.currentState == Lifecycle.State.RESUMED && source.hasWindowFocus() } &&
                        screenshotHas(detail = false, source = true)
                }
                onMain {
                    assertNull("finish must not install a second app-owned exit", top.closeOverride)
                    assertNull("Resuming a retained window must clear stale CLOSE overrides", source.closeOverride)
                    assertTrue("The existing source activity must resume", source.resumes >= 2)
                    assertEquals(Lifecycle.State.DESTROYED, top.lifecycle.currentState)
                }
            }
        } finally {
            onMain { detail?.takeUnless { it.isDestroyed }?.finish() }
            instrumentation.removeMonitor(monitor)
            lastScreenshot?.recycle()
            lastScreenshot = null
        }
    }

    private fun edgeDrag(decor: View): EdgeGesture {
        val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: error("No display screenshot")
        val width = screenshot.width
        val height = screenshot.height
        val y = height * 0.5f
        screenshot.recycle()
        return EdgeGesture(decor, width, y).also { it.drag() }
    }

    private inner class EdgeGesture(
        private val decor: View,
        private val width: Int,
        private val y: Float,
    ) : AutoCloseable {
        private var downAt = 0L
        private lateinit var timing: GestureTiming
        private var x = 1f
        private var finished = false

        fun drag() = perform("hold a real edge Back gesture") { controller ->
            // Espresso has synchronized the target window before this timestamp; its public controller avoids UiAutomation's per-DOWN animation wait.
            downAt = SystemClock.uptimeMillis()
            timing = GestureTiming(stage + 1, downAt).also { gestureTimings.add(it) }
            send(controller, MotionEvent.ACTION_DOWN)
            repeat(16) { step ->
                controller.loopMainThreadForAtLeast(16)
                x = 1f + width * 0.55f * (step + 1) / 16f
                send(controller, MotionEvent.ACTION_MOVE)
            }
        }

        fun cancel() = finish(MotionEvent.ACTION_CANCEL)
        fun commit() = finish(MotionEvent.ACTION_UP)
        override fun close() { if (!finished) cancel() }

        private fun finish(action: Int) {
            if (finished) return
            finished = true
            perform(if (action == MotionEvent.ACTION_CANCEL) "cancel edge Back" else "commit edge Back") {
                send(it, action)
            }
        }

        private fun perform(description: String, action: (UiController) -> Unit) {
            onView(isRoot()).inRoot(withDecorView(sameInstance(decor))).perform(object : ViewAction {
                override fun getConstraints(): Matcher<View> = isRoot()
                override fun getDescription(): String = description
                override fun perform(uiController: UiController, view: View) = action(uiController)
            })
        }

        private fun send(controller: UiController, action: Int) {
            val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            if (action == MotionEvent.ACTION_DOWN) {
                timing.downEventTime = event.eventTime
                timing.injectBefore = SystemClock.uptimeMillis()
            } else if (action == MotionEvent.ACTION_MOVE && timing.firstMoveEventTime == 0L) {
                timing.firstMoveEventTime = event.eventTime
            }
            try {
                check(controller.injectMotionEvent(event)) { "The system must accept the real edge gesture" }
            } finally {
                if (action == MotionEvent.ACTION_DOWN) timing.injectAfter = SystemClock.uptimeMillis()
                event.recycle()
            }
        }
    }

    private class GestureTiming(val phase: Int, val downAt: Long) {
        var downEventTime = 0L
        var injectBefore = 0L
        var injectAfter = 0L
        var firstMoveEventTime = 0L
    }

    private fun screenshotHas(detail: Boolean, source: Boolean): Boolean {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return false
        lastScreenshot?.recycle()
        lastScreenshot = bitmap
        val colors = sampledColors(bitmap)
        lastColorCounts = colors
        return (colors.first > MIN_COLOR_SAMPLES) == detail && (colors.second > MIN_COLOR_SAMPLES) == source
    }

    private fun sampledColors(bitmap: Bitmap): Pair<Int, Int> {
        var detail = 0
        var source = 0
        val hsv = FloatArray(3)
        for (y in bitmap.height / 5 until bitmap.height * 4 / 5 step 12) {
            for (x in 0 until bitmap.width step 12) {
                Color.colorToHSV(bitmap.getPixel(x, y), hsv)
                // The platform dims the source window while preserving its hue.
                if (hsv[1] >= 0.8f && hsv[2] >= 0.25f) {
                    if (hsv[0] in 285f..315f) detail++
                    if (hsv[0] in 105f..135f) source++
                }
            }
        }
        return detail to source
    }

    private fun await(message: String, predicate: () -> Boolean) {
        stage++
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(16)
        }
        val matched = predicate()
        if (!matched) saveFailure(message)
        assertTrue(message, matched)
    }

    private fun saveFailure(message: String) {
        // Keep the exact last sampled frame; another screenshot here would obscure whether the failed predicate observed a committed preview.
        runCatching {
            val directory = File(context.filesDir, "device-evidence").apply { mkdirs() }
            val name = "system-back-$runName-$stage"
            lastScreenshot?.let { bitmap ->
                File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            File(directory, "$name.json").writeText(JSONObject().apply {
                put("stage", stage)
                put("expectation", message)
                put("detail_color_samples", lastColorCounts.first)
                put("source_color_samples", lastColorCounts.second)
                put("sample_threshold", MIN_COLOR_SAMPLES)
                put("width", lastScreenshot?.width ?: 0)
                put("height", lastScreenshot?.height ?: 0)
                put("input_timings", JSONArray().apply {
                    gestureTimings.forEach { timing ->
                        put(JSONObject().apply {
                            put("phase", timing.phase)
                            put("down_at_ms", timing.downAt)
                            put("down_event_time_ms", timing.downEventTime)
                            put("down_inject_before_ms", timing.injectBefore)
                            put("down_inject_after_ms", timing.injectAfter)
                            put("down_inject_elapsed_ms", timing.injectAfter - timing.injectBefore)
                            put("first_move_event_time_ms", timing.firstMoveEventTime)
                            put("first_move_since_down_ms", timing.firstMoveEventTime - timing.downAt)
                        })
                    }
                })
            }.toString())
        }
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        const val MIN_COLOR_SAMPLES = 40
    }
}
