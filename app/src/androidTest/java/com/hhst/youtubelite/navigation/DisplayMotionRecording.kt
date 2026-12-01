package com.hhst.youtubelite.navigation

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.json.JSONObject
import org.junit.Assert.assertTrue

/** Captures compositor frames without slowing a short animation with screenshot IPC. */
internal class DisplayMotionRecording(private val label: String) : AutoCloseable {
    private val requestedAtMs = SystemClock.elapsedRealtime()
    private val projectionAtMs = AtomicLong()
    private val projectionReady = CountDownLatch(1)
    private val metricsOnly = InstrumentationRegistry.getArguments().getString("frameMetricsOnly") == "1"
    private val frameMetrics = if (metricsOnly || InstrumentationRegistry.getArguments().getString("nativeFrameMetrics") == "1")
        NativeWindowFrameMetrics(label) else null
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val token = "motion-$label-${UUID.randomUUID()}"
    private val remote = "/sdcard/Download/$token.mp4"
    private val pid = AtomicInteger()
    private val exit = AtomicInteger(Int.MIN_VALUE)
    private val started = CountDownLatch(1)
    private val finished = CountDownLatch(1)
    private val host = if (!metricsOnly && InstrumentationRegistry.getArguments().getString("hostFrameCapture") == "1")
        HostFrameCapture(token, label) else null
    private val output = if (host == null && !metricsOnly) script("""
        screenrecord --verbose --size 360x800 --bit-rate 1000000 --time-limit 60 $remote </dev/null 2>&1 &
        recorder=${'$'}!
        echo PID:${'$'}recorder
        wait "${'$'}recorder"
        echo EXIT:${'$'}?
    """.trimIndent()) else null
    private val reader = if (host == null && !metricsOnly) Thread {
        try {
            ParcelFileDescriptor.AutoCloseInputStream(requireNotNull(output)).bufferedReader().use { input ->
                input.forEachLine { line ->
                    if (line.startsWith("PID:")) { pid.set(line.removePrefix("PID:").toInt()); started.countDown() }
                    if (line.startsWith("Content area is ") || line.startsWith("Rotated content area is ")) {
                        projectionAtMs.compareAndSet(0L, SystemClock.elapsedRealtime())
                        projectionReady.countDown()
                    }
                    if (line.startsWith("EXIT:")) exit.set(line.removePrefix("EXIT:").toInt())
                }
            }
        } finally { started.countDown(); projectionReady.countDown(); finished.countDown() }
    }.apply { isDaemon = true; start() } else null
    private var stopped = false

    init {
        if (host == null && !metricsOnly) {
            val deadline = requestedAtMs + 10_000L
            fun remaining() = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            try {
                assertTrue("Recorder must start", started.await(remaining(), TimeUnit.MILLISECONDS) && pid.get() > 0 && finished.count > 0)
                // Shell PID precedes codec setup; content-area line marks encoder+projection ready.
                assertTrue("Recorder encoder and display projection must be configured",
                    projectionReady.await(remaining(), TimeUnit.MILLISECONDS) && projectionAtMs.get() > 0L && finished.count > 0)
                val ready = File(instrumentation.targetContext.cacheDir, "$token.recorder-ready.json")
                ready.writeText(JSONObject().put("label", label).put("pid", pid.get())
                    .put("requestedAtMs", requestedAtMs).put("encoderProjectionConfiguredAtMs", projectionAtMs.get())
                    .put("readyWaitMs", projectionAtMs.get() - requestedAtMs)
                    .put("originalStartDeadlineMs", 10_000).put("callerPreAndPostActionWaitUnchanged", true).toString())
                instrumentation.sendStatus(2, Bundle().apply { putString("recorderReady", ready.name) })
            } catch (failure: Throwable) {
                runCatching { close() }
                throw failure
            }
        }
    }

    private fun script(value: String): ParcelFileDescriptor {
        val encoded = Base64.encodeToString(value.toByteArray(), Base64.NO_WRAP)
        return instrumentation.uiAutomation.executeShellCommand("sh -c echo\${IFS}$encoded|base64\${IFS}-d|sh")
    }

    fun stop(): File {
        frameMetrics?.close()
        if (metricsOnly) return File(instrumentation.targetContext.cacheDir, "$token.diagnostic.json").apply {
            writeText(JSONObject().put("diagnosticOnly", true).put("label", label).toString())
        }
        host?.let { return it.stop() }
        if (!stopped) {
            ParcelFileDescriptor.AutoCloseInputStream(script("""
                command=${'$'}(tr '\000' ' ' </proc/${pid.get()}/cmdline)
                case "${'$'}command" in
                    *$remote*) kill -2 ${pid.get()} ;;
                    *) echo RECORDER_IDENTITY_MISMATCH ;;
                esac
            """.trimIndent())).use { assertTrue("Stop only this recording", it.readBytes().isEmpty()) }
            assertTrue("Recorder must flush", finished.await(15, TimeUnit.SECONDS))
            assertEquals("Recorder must exit normally", 0, exit.get())
            stopped = true
        }
        val local = File(instrumentation.targetContext.cacheDir, "$token.mp4")
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat $remote"))
            .use { input -> local.outputStream().use(input::copyTo) }
        assertTrue("Recording must contain frames", local.length() > 0)
        return local
    }

    override fun close() {
        frameMetrics?.close()
        if (metricsOnly) return
        host?.let { it.close(); return }
        if (!stopped) stop()
        if (finished.count == 0L) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("rm -f $remote"))
                .use { it.readBytes() }
        }
        reader?.join(1_000)
    }

    companion object {
        /** The host must inspect every original frame before admitting the enclosing round. */
        fun deferAnalysis(video: File, label: String, artworkColor: String, screenWidth: Int): Boolean {
            if (InstrumentationRegistry.getArguments().getString("deferMotionAnalysis") != "1") return false
            if (InstrumentationRegistry.getArguments().getString("frameMetricsOnly") == "1") {
                File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "$label.json")
                    .writeText(JSONObject().put("diagnosticOnly", true).put("pictureValidationPerformed", false).toString())
                return true
            }
            require(artworkColor == "green" || artworkColor == "blue")
            require(screenWidth > 0 && video.length() > 0)
            if (InstrumentationRegistry.getArguments().getString("hostFrameCapture") == "1") {
                val descriptor = JSONObject(video.readText())
                require(descriptor.getString("format") == HostFrameCapture.FORMAT)
                File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "$label.json")
                    .writeText(JSONObject().put("hostValidationRequired", true)
                        .put("captureFormat", HostFrameCapture.FORMAT)
                        .put("hostCaptureToken", descriptor.getString("token"))
                        .put("artworkColor", artworkColor).put("pageAnchorScreenWidth", screenWidth).toString())
                return true
            }
            File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "$label.json")
                .writeText(JSONObject().put("video", video.absolutePath)
                    .put("hostValidationRequired", true).put("artworkColor", artworkColor)
                    .put("pageAnchorScreenWidth", screenWidth).toString())
            return true
        }

        fun frames(video: File, inspect: (Int, Long, Bitmap) -> Unit) {
            val times = mutableListOf<Long>()
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(video.absolutePath)
                val track = (0 until extractor.trackCount).first {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                }
                extractor.selectTrack(track)
                while (extractor.sampleTime >= 0) {
                    times += extractor.sampleTime
                    if (!extractor.advance()) break
                }
            } finally { extractor.release() }
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(video.absolutePath)
                val count = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)!!.toInt()
                assertEquals("Decoded and encoded frames must match", times.size, count)
                for (start in 0 until count step 8) {
                    retriever.getFramesAtIndex(start, minOf(8, count - start)).forEachIndexed { index, bitmap ->
                        try { inspect(start + index, times[start + index], bitmap) } finally { bitmap.recycle() }
                    }
                }
            } finally { retriever.release() }
        }
    }
}
