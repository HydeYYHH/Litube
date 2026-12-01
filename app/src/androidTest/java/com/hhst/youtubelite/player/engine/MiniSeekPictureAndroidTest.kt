@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.SurfaceView
import androidx.test.core.app.ActivityScenario
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.navigation.awaitWindowFrame
import com.hhst.youtubelite.watch.WatchActivity
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import androidx.activity.ComponentActivity

/** A static transition picture must yield to changing decoded video after docking and restoration. */
class MiniSeekPictureAndroidTest {
    @get:Rule val animations = SystemAnimationsRule()
    @Test fun videoMiniAndRestoredWindowShowNewFramesAfterSeek() = check(music = false)
    @Test fun musicVideoMiniAndRestoredWindowShowNewFramesAfterSeek() = check(music = true)

    private fun check(music: Boolean) {
        OfflineWatchFixture(if (music) "musicSeek01" else "miniSeek001",
            videoAsset = "player/handoff-seek/colors.ts").use { fixture ->
            val homeIntent = Intent(fixture.app, HomeActivity::class.java)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)
            ActivityScenario.launch<HomeActivity>(homeIntent).use { scenario ->
                lateinit var home: HomeActivity
                scenario.onActivity { home = it }
                fixture.await { home.hasWindowFocus() }
                runBlocking { withContext(Dispatchers.Main) { withTimeout(5_000) { assertTrue(awaitWindowFrame(home.window.decorView)) } } }
                var host: Activity? = null
                val label = if (music) "music-mini-seek" else "video-mini-seek"
                val seekMeasurements = JSONArray()
                fun seek(positionMs: Long, red: Boolean, stage: String) {
                    val started = SystemClock.elapsedRealtimeNanos()
                    fixture.instrumentation.runOnMainSync { fixture.model.onSeek(positionMs) }
                    val visibleAfterMs = awaitColor(fixture, "$label-seek-$stage", red, started)
                    seekMeasurements.put(JSONObject().put("stage", stage).put("targetPositionMs", positionMs)
                        .put("visibleAfterMs", visibleAfterMs).put("positionMs", fixture.engine.snapshot.value.positionMs))
                }
                fun open(type: Class<out Activity>, action: () -> Unit): Activity {
                    val monitor = fixture.instrumentation.addMonitor(type.name, null, false)
                    try {
                        fixture.instrumentation.runOnMainSync(action)
                        return requireNotNull(monitor.waitForActivityWithTimeout(10_000))
                    } finally { fixture.instrumentation.removeMonitor(monitor) }
                }
                try {
                    if (music) {
                        val item = MusicEntry(MusicKind.SONG, "Changing picture", fixture.id).queueItem("seek")!!
                        fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(listOf(item)) }
                        host = open(MusicPlayerActivity::class.java) {
                            home.startActivity(MusicPlayerActivity.intent(home).putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true))
                        }
                        fixture.await { fixture.engine.snapshot.value.isPlaying }
                        fixture.instrumentation.runOnMainSync { fixture.model.onMusicVideoView(true) }
                    } else {
                        fixture.launch(source = home)
                        host = fixture.activity
                    }
                    fixture.await { host!!.hasWindowFocus() && fixture.engine.snapshot.value.isPlaying }
                    awaitColor(fixture, "$label-initial", red = false)
                    val prepares = fixture.engine.mediaPrepareCount
                    fixture.instrumentation.runOnMainSync {
                        (host as ComponentActivity).onBackPressedDispatcher.onBackPressed()
                    }
                    fixture.await { fixture.model.uiState.value.mini && home.hasWindowFocus() }
                    awaitColor(fixture, "$label-docked", red = false)
                    seek(15_000, red = true, stage = "red")
                    val type = if (music) MusicPlayerActivity::class.java else WatchActivity::class.java
                    host = open(type) { fixture.model.onMiniRestore() }
                    if (host is WatchActivity) fixture.activity = host as WatchActivity
                    fixture.await { !fixture.model.uiState.value.mini && host!!.hasWindowFocus() }
                    awaitColor(fixture, "$label-restored-red", red = true)
                    seek(5_000, red = false, stage = "blue")
                    assertEquals("Seeks and host changes must not prepare the same source again", prepares, fixture.engine.mediaPrepareCount)
                    assertTrue(fixture.engine.snapshot.value.isPlaying)
                    File(fixture.app.filesDir, "$label-metrics.json").writeText(JSONObject()
                        .put("kind", if (music) "music-video" else "video").put("measurements", seekMeasurements)
                        .put("complete", seekMeasurements.length() == 2).put("extraPrepares", fixture.engine.mediaPrepareCount - prepares).toString())
                } finally {
                    fixture.instrumentation.runOnMainSync { host?.takeUnless { it.isDestroyed || it.isFinishing }?.finish() }
                }
            }
        }
    }

    private fun awaitColor(fixture: OfflineWatchFixture, label: String, red: Boolean,
        startedNanos: Long = SystemClock.elapsedRealtimeNanos()): Double {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        var last: Bitmap? = null
        var pixels = 0
        val surfaceField = fixture.engine.javaClass.getDeclaredField("videoSurface").apply { isAccessible = true }
        try {
            while (SystemClock.elapsedRealtime() < deadline) {
                last?.recycle()
                last = fixture.instrumentation.uiAutomation.takeScreenshot()
                pixels = 0
                val bounds = Rect()
                fixture.instrumentation.runOnMainSync {
                    (surfaceField.get(fixture.engine) as? SurfaceView)?.getGlobalVisibleRect(bounds)
                }
                last?.let { frame ->
                    for (y in (bounds.top + 2).coerceIn(0, frame.height) until bounds.bottom.coerceIn(0, frame.height) step 4)
                        for (x in (bounds.left + 2).coerceIn(0, frame.width) until bounds.right.coerceIn(0, frame.width) step 4) {
                        val color = frame.getPixel(x, y)
                        val primary = if (red) Color.red(color) else Color.blue(color)
                        val other = if (red) Color.blue(color) else Color.red(color)
                        if (primary > 100 && primary > maxOf(other, Color.green(color)) + 80) pixels++
                    }
                }
                if (pixels >= 128) return (SystemClock.elapsedRealtimeNanos() - startedNanos) / 1_000_000.0
                SystemClock.sleep(100)
            }
            throw AssertionError("$label must display newly decoded ${if (red) "red" else "blue"} video, samples=$pixels; ${fixture.engine.snapshot.value}")
        } finally {
            last?.let { frame ->
                File(fixture.app.filesDir, "$label.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
                frame.recycle()
            }
        }
    }
}
