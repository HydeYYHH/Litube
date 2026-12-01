@file:OptIn(UnstableApi::class)
package com.hhst.youtubelite.music

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.annotation.OptIn
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import androidx.media3.common.util.UnstableApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Optional diagnostic only. Normal continuity and performance runs never start it. */
internal class MusicFrameTrace(private val fixture: OfflineWatchFixture, label: String) : AutoCloseable {
    private val output = File(fixture.app.filesDir, "$label-pixel-trace.json")
    private val samples = JSONArray()
    private val surfaceField = fixture.engine.javaClass.getDeclaredField("videoSurface").apply { isAccessible = true }
    @Volatile private var closed = false
    private val observer = Thread({
        while (!closed) {
            val row = JSONObject().put("elapsedNs", SystemClock.elapsedRealtimeNanos())
            val bitmap = Bitmap.createBitmap(40, 24, Bitmap.Config.ARGB_8888)
            val completed = CountDownLatch(1)
            try {
                fixture.instrumentation.runOnMainSync {
                    val state = fixture.engine.snapshot.value
                    val surface = surfaceField.get(fixture.engine) as? SurfaceView
                    row.put("firstFrame", state.firstFrameRendered).put("prepared", state.prepared)
                        .put("hasRenderedVideoFrame", state.hasRenderedVideoFrame)
                        .put("playing", state.isPlaying).put("buffering", state.isBuffering)
                        .put("positionMs", state.positionMs)
                        .put("outputGeneration", fixture.engine.videoOutputGeneration)
                        .put("mini", fixture.model.uiState.value.mini)
                        .put("surface", surface?.let(System::identityHashCode))
                        .put("shown", surface?.isShown).put("valid", surface?.holder?.surface?.isValid)
                        .put("windowVisibility", surface?.windowVisibility)
                        .put("width", surface?.width).put("height", surface?.height)
                        .put("focused", surface?.hasWindowFocus())
                    if (surface?.holder?.surface?.isValid == true) {
                        PixelCopy.request(surface, bitmap, { result ->
                            row.put("copyResult", result)
                            completed.countDown()
                        }, Handler(Looper.getMainLooper()))
                    } else completed.countDown()
                }
                if (completed.await(1, TimeUnit.SECONDS)) {
                    var blue = 0
                    for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                        val color = bitmap.getPixel(x, y)
                        if (Color.blue(color) > 100 && Color.blue(color) > maxOf(Color.red(color), Color.green(color)) + 80) blue++
                    }
                    row.put("bluePixels", blue)
                        .put("centerArgb", bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                } else row.put("copyTimedOut", true)
            } catch (error: Exception) {
                row.put("probeError", error.javaClass.name)
            } finally {
                // A delayed PixelCopy callback can still own the destination.
                if (completed.count == 0L) bitmap.recycle()
                synchronized(samples) { samples.put(row) }
            }
            SystemClock.sleep(50)
        }
    }, "music-frame-trace").apply { isDaemon = true; start() }

    fun mark(phase: String) = synchronized(samples) {
        samples.put(JSONObject().put("phase", phase).put("elapsedNs", SystemClock.elapsedRealtimeNanos()))
    }

    override fun close() {
        closed = true
        observer.join(3_000)
        synchronized(samples) { output.writeText(samples.toString()) }
    }
}
