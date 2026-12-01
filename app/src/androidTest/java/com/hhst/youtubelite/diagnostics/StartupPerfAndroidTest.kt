@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.diagnostics

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.extractor.ExtractionDiagnostics
import com.hhst.youtubelite.player.engine.PlaybackApi
import com.hhst.youtubelite.watch.WatchActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import com.hhst.youtubelite.BuildConfig

/** Production-host startup driver; `startupSecond` pins a second video — without it engine.play short-circuits an already-prepared item. */
class StartupPerfAndroidTest {
    private val measurements = JSONArray()
    private var requestedStartSeconds: Long? = null
    private var mediaCacheBefore = JSONObject()

    @Test fun startupPhasesUnderExplicitCacheConditions() = runBlocking(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("startupPerf") == "1")
        val videoId = arguments.getString("videoId")?.trim().orEmpty()
        assumeTrue(videoId.matches(Regex("[A-Za-z0-9_-]{11}")))
        val scenario = arguments.getString("startupScenario", "cold")!!.trim()
        val rep = arguments.getString("startupRep", "1")!!.trim()
        val launches = (arguments.getString("startupLaunches", "1")?.toIntOrNull() ?: 1).coerceIn(1, 2)
        val second = arguments.getString("startupSecond")?.trim().orEmpty()
            .takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        requestedStartSeconds = arguments.getString("startupStartSeconds")?.toLongOrNull()?.takeIf { it >= 0 }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var engine: PlaybackApi

        repeat(launches) { index ->
            val launch = index + 1
            val target = if (launch == 2 && second != null) second else videoId
            if (launch == 2) {
                instrumentation.runOnMainSync { engine.stop() }
                delay(500)
            }
            val cachedFiles = File(instrumentation.targetContext.cacheDir, "player").walkTopDown()
                .filter { it.isFile && it.name.endsWith(".exo") }.toList()
            mediaCacheBefore = JSONObject().put("files", cachedFiles.size).put("bytes", cachedFiles.sumOf { it.length() })
            if (launch == 1 && arguments.getString("startupExpectEmptyMediaCache") == "1")
                assertTrue("Cold playback requires an empty media cache", cachedFiles.isEmpty())
            val run = "$scenario-$rep-$launch"
            AppLog.event(AppLog.Category.APP, "startup_perf.begin", mapOf(
                "run" to run, "scenario" to scenario, "rep" to rep, "launch" to launch,
                "condition" to when {
                    scenario == "next" && launch == 1 -> "next_setup_playback"
                    scenario == "next" -> "related_id_resolved"
                    launch == 1 && scenario == "warm" -> "fresh_process"
                    launch == 1 -> "fresh_process_first_playback"
                    second != null -> "warm_process_new_video"
                    else -> "warm_process_replay"
                }))
            val measurement = StartupMeasurement(GlobalContext.get().get<ExtractionDiagnostics>())
            val started = measurement.startedAt
            var finished = false
            val deadline = started + 90_000
            measurement.observeInBackground { target }.use { _ ->
                val intent = WatchActivity.intent(instrumentation.targetContext, target).apply {
                    requestedStartSeconds?.let { putExtra(WatchActivity.EXTRA_START_SECONDS, it) }
                }
                ActivityScenario.launch<WatchActivity>(intent).use {
                    measurement.launchReturned()
                    instrumentation.runOnMainSync { engine = GlobalContext.get().get() }
                    while (SystemClock.elapsedRealtime() < deadline) {
                        val state = engine.snapshot.value
                        if (measurement.reachedFirstFrame()) { finished = true; break }
                        if (state.videoId == target && state.error != null) break
                        delay(50)
                    }
                    val elapsed = measurement.elapsedMillis()
                    record(measurement, launch, scenario)
                    if (scenario == "next" && finished) {
                        // Measure the skip while the watch surface is still attached, the production Next condition; after close() the surface is gone and the first-frame gate never opens.
                        delay(300)
                        val state = engine.snapshot.value
                        AppLog.event(AppLog.Category.APP, "startup_perf.end", mapOf(
                            "run" to run, "scenario" to scenario, "rep" to rep, "launch" to launch,
                            "elapsed_ms" to elapsed,
                            "first_frame" to finished, "playing" to state.isPlaying,
                            "failed" to (state.error != null), "position_ms" to state.positionMs))
                        nextVideoStartup(instrumentation, engine, run, rep)
                        return@repeat
                    }
                    // Keep the playback surface and foreground alive through the end marker and log flush; closing first can trip the device runner's foreground protection during cleanup.
                    delay(300)
                    val state = engine.snapshot.value
                    AppLog.event(AppLog.Category.APP, "startup_perf.end", mapOf(
                        "run" to run, "scenario" to scenario, "rep" to rep, "launch" to launch,
                        "elapsed_ms" to elapsed, "first_frame" to finished,
                        "playing" to state.isPlaying, "failed" to (state.error != null),
                        "position_ms" to state.positionMs))
                    try {
                        AppLog.flush(3_000)
                        assertTrue("Startup did not reach first frame in ${elapsed}ms (run $run)", finished)
                    } finally {
                        // This task belongs to the test; avoid the interactive mini-player handoff in finish(), including when the startup assertion fails.
                        it.onActivity { host -> host.finishAndRemoveTask() }
                    }
                }
            }
            if (scenario == "next") {
                nextVideoStartup(instrumentation, engine, run, rep)
                return@repeat
            }
        }
    }

    private suspend fun nextVideoStartup(
        instrumentation: Instrumentation,
        engine: PlaybackApi, run: String, rep: String) {
        val viewModel = GlobalContext.get().get<PlayerViewModel>()
        val settleDeadline = SystemClock.elapsedRealtime() + 25_000
        while (SystemClock.elapsedRealtime() < settleDeadline && !viewModel.uiState.value.hasNext) delay(200)
        val current = engine.snapshot.value.videoId ?: return
        val nextRun = "$run-next"
        AppLog.event(AppLog.Category.APP, "startup_perf.begin", mapOf(
            "run" to nextRun, "scenario" to "next", "rep" to rep, "launch" to 2,
            "condition" to "related_id_resolved"))
        val measurement = StartupMeasurement(GlobalContext.get().get<ExtractionDiagnostics>())
        val started = measurement.startedAt
        measurement.observeInBackground { engine.snapshot.value.videoId?.takeUnless { it == current } }.use {
            instrumentation.runOnMainSync { viewModel.skipToNext() }
            var finished = false
            val deadline = started + 90_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val state = engine.snapshot.value
                if (measurement.reachedFirstFrame()) {
                    finished = true; break
                }
                if (state.videoId != current && state.error != null) break
                delay(50)
            }
            val elapsed = measurement.elapsedMillis()
            record(measurement, 2, "next")
            delay(300)
            AppLog.event(AppLog.Category.APP, "startup_perf.end", mapOf(
                "run" to nextRun, "scenario" to "next", "rep" to rep, "launch" to 2,
                "elapsed_ms" to elapsed, "first_frame" to finished,
                "playing" to engine.snapshot.value.isPlaying,
                "failed" to (engine.snapshot.value.error != null)))
            assertTrue("Next-video startup did not reach first frame in ${elapsed}ms (run $nextRun)", finished)
            AppLog.flush(3_000)
        }
    }

    private fun record(measurement: StartupMeasurement, index: Int, scenario: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val label = scenario.takeIf { it in setOf("cold", "warm", "replay", "next") } ?: "other"
        val result = measurement.result(index).put("mode", "watch").put("scenario", label)
            .put("variant", BuildConfig.BUILD_TYPE)
            .put("requestedStartSeconds", requestedStartSeconds ?: JSONObject.NULL)
            .put("mediaCacheBefore", mediaCacheBefore)
        measurements.put(result)
        File(instrumentation.targetContext.filesDir, "playback-startup.json").writeText(measurements.toString(2))
        instrumentation.sendStatus(2, Bundle().apply { putString("startupPerformance", result.toString()) })
    }
}
