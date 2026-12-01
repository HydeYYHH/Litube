package com.hhst.youtubelite.shorts

import android.os.SystemClock
import android.os.Bundle
import android.app.Activity
import android.app.Application
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.player.engine.PlaybackApi
import com.hhst.youtubelite.diagnostics.StartupMeasurement
import com.hhst.youtubelite.extractor.ExtractionDiagnostics
import com.hhst.youtubelite.extractor.VideoId
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Opt-in real UI observation; latency is recorded, never asserted against a network-dependent limit. */
class ShortsStartupAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun settledSwipesReachActualVideoFrames() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1")
        val steps = (arguments.getString("startupSteps")?.toIntOrNull() ?: 4).coerceIn(1, 10)
        val dwellMs = (arguments.getString("startupDwellMs")?.toLongOrNull() ?: 3_000L).coerceIn(0, 15_000)
        val timeoutMs = (arguments.getString("startupTimeoutMs")?.toLongOrNull() ?: 20_000L).coerceIn(5_000, 90_000)
        val seed = arguments.getString("shortsVideoId")?.let(VideoId::parse)
        val diagnostics = GlobalContext.get().get<ExtractionDiagnostics>()
        val trace = JSONArray()
        val openedAt = SystemClock.elapsedRealtime()
        var measurement = StartupMeasurement(diagnostics)
        val activity = AtomicReference<ShortsActivity?>()
        val application = instrumentation.targetContext.applicationContext as Application
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(host: Activity) {
                if (host is ShortsActivity) activity.set(host)
            }
            override fun onActivityDestroyed(host: Activity) { activity.compareAndSet(host as? ShortsActivity, null) }
            override fun onActivityCreated(host: Activity, state: Bundle?) {}
            override fun onActivityResumed(host: Activity) {}
            override fun onActivityPaused(host: Activity) {}
            override fun onActivityStopped(host: Activity) {}
            override fun onActivitySaveInstanceState(host: Activity, state: Bundle) {}
        }
        application.registerActivityLifecycleCallbacks(lifecycle)
        val initialObserver = measurement.observeInBackground {
            activity.get()?.shortsViewModel?.uiState?.value?.currentItemId
        }
        try {
            ActivityScenario.launch<ShortsActivity>(ShortsActivity.intent(instrumentation.targetContext, seed)).use { scenario ->
                measurement.launchReturned()
                val player = GlobalContext.get().get<PlaybackApi>()
                fun current(): String? = activity.get()?.shortsViewModel?.uiState?.value?.currentItemId
                fun record(result: JSONObject) {
                    trace.put(result)
                    File(instrumentation.targetContext.filesDir, "shorts-startup.json").writeText(trace.toString(2))
                    instrumentation.sendStatus(2, Bundle().apply { putString("shortsStartup", result.toString()) })
                }
                var observer = initialObserver
                try {
                    repeat(steps) { step ->
                        val previous = if (step == 0) null else current()
                        if (step > 0) {
                            observer.close()
                            measurement = StartupMeasurement(diagnostics)
                            observer = measurement.observeInBackground { current()?.takeUnless { it == previous } }
                        }
                        if (step > 0) compose.onNodeWithTag("shorts-pager").performTouchInput { swipeUp() }
                        var framed = false
                        val deadline = SystemClock.elapsedRealtime() + timeoutMs
                        while (SystemClock.elapsedRealtime() < deadline) {
                            compose.mainClock.advanceTimeByFrame()
                            var focused = false
                            val foreground = JSONObject().put("scenarioState", scenario.state.name)
                            scenario.onActivity { host ->
                                focused = host.hasWindowFocus()
                                foreground.put("windowFocused", focused)
                                    .put("resumed", host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                    .put("finishing", host.isFinishing).put("destroyed", host.isDestroyed)
                                    .put("decorVisible", host.window.decorView.visibility == View.VISIBLE)
                                    .put("inPip", host.isInPictureInPictureMode)
                            }
                            if (!focused && SystemClock.elapsedRealtime() - openedAt >= 1_000) {
                                record(measurement.result(step).put("seeded", seed != null)
                                    .put("foregroundGuard", foreground))
                                error("Shorts lost foreground; stopping device interaction")
                            }
                            if (measurement.reachedFirstFrame()) {
                                framed = true
                                break
                            }
                            Thread.sleep(40)
                        }
                        val state = player.snapshot.value
                        val result = measurement.result(step).put("seeded", seed != null)
                            .put("height", state.videoHeight).put("width", state.videoWidth)
                            .put("failed", state.error != null)
                        record(result)
                        assertTrue("No actual frame after settled swipe $step", framed)
                        // Compose's test clock must advance during viewing too: first-frame effects start the next prefetch, and sleeping alone postpones them until the swipe.
                        val dwellUntil = SystemClock.elapsedRealtime() + dwellMs
                        while (SystemClock.elapsedRealtime() < dwellUntil) {
                            compose.mainClock.advanceTimeByFrame()
                            Thread.sleep(40)
                        }
                    }
                } finally { observer.close() }
            }
        } finally {
            initialObserver.close()
            application.unregisterActivityLifecycleCallbacks(lifecycle)
        }
    }
}
