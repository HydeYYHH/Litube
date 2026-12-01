package com.hhst.youtubelite.navigation

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Test-only per-window reports. The callback copies the reused metrics; serialization runs after detachment. */
internal class NativeWindowFrameMetrics(private val label: String) : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private val thread = HandlerThread("test-window-frame-metrics").apply { start() }
    private val handler = Handler(thread.looper)
    private data class Sample(val window: String, val metrics: FrameMetrics, val dropped: Int)
    private val samples = mutableListOf<Sample>()
    private val windows = linkedMapOf<Window, Window.OnFrameMetricsAvailableListener>()
    private val startedNs = System.nanoTime()
    private var closed = false
    private fun attach(activity: Activity) {
        val window = activity.window ?: return
        if (windows.containsKey(window)) return
        val name = activity.javaClass.simpleName + "@" + System.identityHashCode(window)
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            samples.add(Sample(name, FrameMetrics(metrics), dropped))
        }
        windows[window] = listener
        window.addOnFrameMetricsAvailableListener(listener, handler)
    }
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) = attach(activity)
        override fun onActivityResumed(activity: Activity) = attach(activity)
        override fun onActivityStarted(activity: Activity) = attach(activity)
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
    init {
        instrumentation.runOnMainSync {
            app.registerActivityLifecycleCallbacks(lifecycle)
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            for (stage in listOf(Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED))
                monitor.getActivitiesInStage(stage).forEach(::attach)
        }
    }
    override fun close() {
        if (closed) return
        closed = true
        val stoppedNs = System.nanoTime()
        instrumentation.runOnMainSync {
            app.unregisterActivityLifecycleCallbacks(lifecycle)
            windows.forEach { (window, listener) -> window.removeOnFrameMetricsAvailableListener(listener) }
        }
        val drained = CountDownLatch(1)
        handler.post { drained.countDown() }
        check(drained.await(10, TimeUnit.SECONDS))
        thread.quitSafely(); thread.join(10_000)
        check(!thread.isAlive)
        val fields = linkedMapOf("totalNs" to FrameMetrics.TOTAL_DURATION,
            "deadlineNs" to FrameMetrics.DEADLINE, "firstDraw" to FrameMetrics.FIRST_DRAW_FRAME,
            "intendedVsyncNs" to FrameMetrics.INTENDED_VSYNC_TIMESTAMP,
            "vsyncNs" to FrameMetrics.VSYNC_TIMESTAMP, "unknownDelayNs" to FrameMetrics.UNKNOWN_DELAY_DURATION,
            "inputNs" to FrameMetrics.INPUT_HANDLING_DURATION, "animationNs" to FrameMetrics.ANIMATION_DURATION,
            "layoutNs" to FrameMetrics.LAYOUT_MEASURE_DURATION, "drawNs" to FrameMetrics.DRAW_DURATION,
            "syncNs" to FrameMetrics.SYNC_DURATION, "commandNs" to FrameMetrics.COMMAND_ISSUE_DURATION,
            "swapNs" to FrameMetrics.SWAP_BUFFERS_DURATION, "gpuNs" to FrameMetrics.GPU_DURATION)
        val rows = JSONArray()
        samples.forEach { sample ->
            val row = JSONObject().put("window", sample.window).put("droppedReports", sample.dropped)
            fields.forEach { (name, id) -> row.put(name, sample.metrics.getMetric(id)) }; rows.put(row)
        }
        File(app.filesDir, "$label-native-frame-metrics.json").writeText(JSONObject()
            .put("label", label).put("startedNs", startedNs).put("stoppedNs", stoppedNs)
            .put("diagnosticOnly", true).put("frames", rows).toString())
    }
}
