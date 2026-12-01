package com.hhst.youtubelite.navigation

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertTrue

/** Coordinates actual emulator framebuffer reads; the host owns their original bytes and timing. */
internal class HostFrameCapture(private val token: String, label: String) : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val cache = instrumentation.targetContext.cacheDir
    private val ready = File(cache, "host-capture-$token.ready")
    private val done = File(cache, "host-capture-$token.done")
    private val failure = File(cache, "host-capture-$token.error")
    private val descriptor = File(cache, "$token.capture.json")
    private var stopped = false

    init {
        require(InstrumentationRegistry.getArguments().getString("deferMotionAnalysis") == "1")
        descriptor.writeText(JSONObject().put("format", FORMAT).put("token", token)
            .put("label", label).toString())
        instrumentation.sendStatus(2, Bundle().apply {
            putString("hostCaptureStart", JSONObject().put("token", token).put("label", label).toString())
        })
        await(ready, "start")
    }

    fun stop(): File {
        if (!stopped) {
            instrumentation.sendStatus(2, Bundle().apply { putString("hostCaptureStop", token) })
            await(done, "stop")
            stopped = true
        }
        return descriptor
    }

    private fun await(flag: File, phase: String) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!flag.exists() && !failure.exists() && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(10)
        }
        assertTrue("Host capture $phase failed: ${failure.takeIf(File::exists)?.readText()}", !failure.exists())
        assertTrue("Host capture $phase was not acknowledged", flag.exists())
    }

    override fun close() { if (!stopped) stop() }

    companion object { const val FORMAT = "emulator-framebuffer-observations-v1" }
}
