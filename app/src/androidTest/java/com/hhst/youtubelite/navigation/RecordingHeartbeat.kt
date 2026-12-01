package com.hhst.youtubelite.navigation

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.IdentityHashMap

/** Makes static handoff frames observable to screenrecord's variable-rate compositor capture. */
internal class RecordingHeartbeat : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val hostCapture = InstrumentationRegistry.getArguments().getString("hostFrameCapture") == "1"
    private val displayClock = if (!hostCapture && InstrumentationRegistry.getArguments().getString("displayHeartbeat") == "1")
        DisplayRecordingHeartbeat(instrumentation.targetContext) else null
    private val monitor = ActivityLifecycleMonitorRegistry.getInstance()
    private val markers = IdentityHashMap<Activity, Marker>()
    private val callback = ActivityLifecycleCallback { activity, stage ->
        when (stage) {
            Stage.CREATED, Stage.RESUMED -> install(activity)
            Stage.STOPPED, Stage.DESTROYED -> remove(activity)
            else -> Unit
        }
    }

    init {
        if (!hostCapture && displayClock == null) instrumentation.runOnMainSync {
            monitor.addLifecycleCallback(callback)
            listOf(Stage.STARTED, Stage.RESUMED, Stage.PAUSED).forEach { stage ->
                monitor.getActivitiesInStage(stage).forEach(::install)
            }
        }
    }

    private fun install(activity: Activity) {
        if (markers.containsKey(activity) || activity.isDestroyed) return
        val decor = activity.window.decorView as? ViewGroup ?: return
        val marker = Marker(activity, decor)
        markers[activity] = marker
        decor.overlay.add(marker)
    }

    private fun remove(activity: Activity) {
        markers.remove(activity)?.let { marker ->
            marker.stop()
            marker.host.overlay.remove(marker)
        }
    }

    override fun close() {
        if (hostCapture) return
        if (displayClock != null) { displayClock.close(); return }
        instrumentation.runOnMainSync {
            monitor.removeLifecycleCallback(callback)
            markers.keys.toList().forEach(::remove)
        }
    }

    private class Marker(activity: Activity, val host: ViewGroup) : View(activity) {
        private val paint = Paint()
        private var light = false
        private val tick = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow) return
                val y = host.height / 2
                if (top != y || width != 8) layout(8, y, 16, y + 8)
                light = !light
                invalidate()
                postOnAnimation(this)
            }
        }
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); postOnAnimation(tick) }
        override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
        fun stop() { removeCallbacks(tick) }
        override fun onDraw(canvas: Canvas) {
            paint.color = if (light) Color.WHITE else Color.DKGRAY
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }
}
