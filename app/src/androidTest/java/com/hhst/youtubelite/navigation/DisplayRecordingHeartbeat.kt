package com.hhst.youtubelite.navigation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Independent capture clock; Activity stop/draw gates must not make retained frames unobservable. */
internal class DisplayRecordingHeartbeat(context: Context) : AutoCloseable {
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val thread = HandlerThread("display-recording-heartbeat").apply { start() }
    private val handler = Handler(thread.looper)
    private val manager = context.getSystemService(WindowManager::class.java)
    private val paint = Paint()
    private var marker: View? = null
    private var light = false
    private val layout = WindowManager.LayoutParams(24, 24,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.OPAQUE).apply { gravity = Gravity.TOP or Gravity.LEFT; x = 8; setTitle("Recording clock") }
    private val tick = object : Runnable {
        override fun run() {
            val view = marker ?: return
            val height = if (Build.VERSION.SDK_INT >= 30) manager.currentWindowMetrics.bounds.height()
                else DisplayMetrics().also { @Suppress("DEPRECATION") manager.defaultDisplay.getRealMetrics(it) }.heightPixels
            val y = height / 2
            if (layout.y != y) { layout.y = y; manager.updateViewLayout(view, layout) }
            light = !light
            view.invalidate()
            handler.postDelayed(this, 32)
        }
    }

    init {
        // CTS uses these temporary identities for test windows without changing the app manifest.
        automation.adoptShellPermissionIdentity("android.permission.INTERNAL_SYSTEM_WINDOW", "android.permission.SYSTEM_ALERT_WINDOW")
        try {
        val ready = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        handler.post {
            try {
                marker = object : View(context) {
                    override fun onDraw(canvas: Canvas) {
                        paint.color = if (light) Color.WHITE else Color.DKGRAY
                        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
                    }
                }.also { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; manager.addView(it, layout) }
                handler.post(tick)
            } catch (error: Throwable) { failure.set(error) }
            finally { ready.countDown() }
        }
        if (!ready.await(5, TimeUnit.SECONDS)) {
            thread.quitSafely()
            error("Recording clock did not attach")
        }
        failure.get()?.let { throw it }
        } catch (error: Throwable) {
            thread.quitSafely()
            automation.dropShellPermissionIdentity()
            throw error
        }
    }

    override fun close() {
        val done = CountDownLatch(1)
        handler.post {
            try { handler.removeCallbacks(tick); marker?.let(manager::removeViewImmediate); marker = null }
            finally { done.countDown() }
        }
        try {
            check(done.await(5, TimeUnit.SECONDS)) { "Recording clock did not detach" }
        } finally {
            thread.quitSafely(); thread.join(5_000)
            automation.dropShellPermissionIdentity()
        }
    }
}
