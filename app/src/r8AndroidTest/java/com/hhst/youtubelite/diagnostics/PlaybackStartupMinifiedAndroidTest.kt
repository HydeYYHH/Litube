package com.hhst.youtubelite.diagnostics

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.lang.Long as JavaLong
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class PlaybackStartupMinifiedAndroidTest {
    @Test fun optimizedProductionWatchReachesAnActualFirstFrame() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("minifiedStartupPerf") == "1")
        val videoId = arguments.getString("videoId").orEmpty().trim()
        assumeTrue(videoId.matches(Regex("[A-Za-z0-9_-]{11}")))
        val mode = arguments.getString("startupMode", "watch")!!
        require(mode in setOf("watch", "shorts"))
        val startSeconds = arguments.getString("startupStartSeconds", "0")!!.toLong()
        require(startSeconds >= 0)
        if (mode == "shorts") require(startSeconds == 0L) { "Cold Shorts must start at zero" }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val bridge = target.classLoader.loadClass("com.hhst.youtubelite.diagnostics.PlaybackStartupProbe")
        val snapshot = bridge.getMethod("snapshotFor", String::class.java)
        val matchesMode = bridge.getMethod("matchesPlaybackMode", String::class.java, String::class.java)
        val entryIntent = bridge.getMethod("entryIntent", Context::class.java, String::class.java, String::class.java, JavaLong.TYPE)
        val mark = bridge.getMethod("mark")
        val report = bridge.getMethod("report", JavaLong.TYPE, JavaLong.TYPE, JavaLong.TYPE)
        val phaseSnapshot = bridge.getMethod("phaseSnapshot", JavaLong.TYPE, JavaLong.TYPE)
        val variant = bridge.getMethod("variant").invoke(null) as String
        assertEquals("minifiedDebug", variant)
        bridge.getMethod("requireFreshHost").invoke(null)
        val cacheSetupStarted = SystemClock.elapsedRealtime()
        val cacheSetup = if (arguments.getString("startupClearMediaCache") == "1") {
            JSONObject(bridge.getMethod("clearMediaCache", Context::class.java).invoke(null, target) as String)
        } else JSONObject().put("clearRequested", false).put("cleared", false)
        cacheSetup.put("durationMs", SystemClock.elapsedRealtime() - cacheSetupStarted)
        val cachedFiles = File(target.cacheDir, "player").walkTopDown()
            .filter { it.isFile && it.name.endsWith(".exo") }.toList()
        val cacheState = JSONObject().put("files", cachedFiles.size).put("bytes", cachedFiles.sumOf { it.length() })
        if (mode == "shorts" || arguments.getString("startupExpectEmptyMediaCache") == "1")
            assertTrue("Cold playback requires an empty media cache", cachedFiles.isEmpty())

        val diagnosticMark = mark.invoke(null) as Long
        val startedAt = SystemClock.elapsedRealtime()
        val startedAtNanos = System.nanoTime()
        val selectedAt = AtomicLong(-1)
        val preparedAt = AtomicLong(-1)
        val frameAt = AtomicLong(-1)
        val endMark = AtomicLong(-1)
        val failed = AtomicBoolean()
        val observerFailed = AtomicBoolean()
        val stopped = AtomicBoolean()
        val phaseEvents = JSONArray()
        var phaseSequence = 0L
        var phaseDropped = 0
        fun collectPhases() = synchronized(phaseEvents) {
            val snapshotResult = JSONObject(phaseSnapshot.invoke(null, phaseSequence, startedAt) as String)
            phaseSequence = snapshotResult.getLong("sequence")
            val events = snapshotResult.getJSONArray("events")
            for (index in 0 until events.length()) {
                if (phaseEvents.length() < 2048) phaseEvents.put(events.getJSONObject(index)) else phaseDropped++
            }
        }
        val observer = Executors.newSingleThreadExecutor()
        val watching = observer.submit {
            try {
                var nextPhaseRead = startedAt
                while (!stopped.get()) {
                    if (SystemClock.elapsedRealtime() >= nextPhaseRead) {
                        collectPhases()
                        nextPhaseRead = SystemClock.elapsedRealtime() + 500
                    }
                    val state = snapshot.invoke(null, videoId) as LongArray?
                    if (state != null) {
                        val now = SystemClock.elapsedRealtime()
                        selectedAt.compareAndSet(-1, now)
                        if (state[0] == 1L) preparedAt.compareAndSet(-1, now)
                        if (state[2] == 1L) { failed.set(true); break }
                        if (state[1] == 1L) {
                            check(matchesMode.invoke(null, videoId, mode) as Boolean) { "Unexpected production playback mode" }
                            endMark.set(mark.invoke(null) as Long)
                            frameAt.set(now)
                            break
                        }
                    }
                    Thread.sleep(10)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Throwable) {
                observerFailed.set(true)
            }
        }
        var activity: Activity? = null
        var launchReturnedAt = -1L
        var zeroStartConfirmed = mode != "shorts"
        try {
            val intent = entryIntent.invoke(null, target, mode, videoId, startSeconds) as Intent
            activity = instrumentation.startActivitySync(intent)
            launchReturnedAt = SystemClock.elapsedRealtime()
            val deadline = startedAt + 90_000
            while (frameAt.get() < 0 && !failed.get() && !observerFailed.get() && SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(20)
        } finally {
            stopped.set(true)
            watching.cancel(true)
            observer.shutdownNow()
            collectPhases()
            val phaseCopy = synchronized(phaseEvents) {
                JSONArray().apply {
                    val frameMs = frameAt.get().takeIf { it >= 0 }?.minus(startedAt)
                    for (index in 0 until phaseEvents.length()) {
                        val event = phaseEvents.getJSONObject(index)
                        if (frameMs == null || event.getLong("endMs") <= frameMs) put(event)
                    }
                }
            }
            if (mode == "shorts") zeroStartConfirmed = (0 until phaseCopy.length()).any { index ->
                val event = phaseCopy.getJSONObject(index)
                event.getString("stage") == "resume.selected" &&
                    event.getJSONObject("fields").optLong("position_ms", -1) == 0L
            }
            val result = JSONObject(report.invoke(null, diagnosticMark, endMark.get(), startedAtNanos) as String)
                .put("mode", mode).put("variant", variant).put("requestedStartSeconds", startSeconds)
                .put("zeroStartConfirmed", if (mode == "shorts") zeroStartConfirmed else JSONObject.NULL)
                .put("mediaCacheBefore", cacheState)
                .put("mediaCacheSetup", cacheSetup)
                .put("selectedMs", elapsed(selectedAt.get(), startedAt))
                .put("preparedMs", elapsed(preparedAt.get(), startedAt))
                .put("firstFrameMs", elapsed(frameAt.get(), startedAt))
                .put("launchReturnedMs", elapsed(launchReturnedAt, startedAt))
                .put("firstFrame", frameAt.get() >= 0).put("failed", failed.get())
                .put("observerFailed", observerFailed.get())
                .put("appPhases", phaseCopy)
                .put("appPhasesDropped", synchronized(phaseEvents) { phaseDropped })
            val json = result.toString(2)
            File(target.filesDir, "device-evidence").apply { mkdirs() }
                .resolve(if (mode == "shorts") "minified-shorts-startup.json" else "minified-playback-startup.json").writeText(json)
            instrumentation.sendStatus(0, Bundle().apply { putString("startupPerformance", json) })
            instrumentation.runOnMainSync { activity?.finishAndRemoveTask() }
        }
        assertTrue("The optimized $mode host did not reach an actual first frame", frameAt.get() >= 0)
        assertTrue("The first short did not start at zero", zeroStartConfirmed)
        assertTrue("The first-frame observer failed", !observerFailed.get())
        assertTrue("Playback failed before first frame", !failed.get())
    }

    private fun elapsed(value: Long, startedAt: Long): Any =
        if (value < 0) JSONObject.NULL else value - startedAt
}
