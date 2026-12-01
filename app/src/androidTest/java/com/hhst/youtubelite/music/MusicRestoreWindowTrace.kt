package com.hhst.youtubelite.music

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.compose.runtime.State
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import com.hhst.youtubelite.ui.ContentActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.IdentityHashMap

/** Observes the existing draw gate; it never changes whether a frame is admitted. */
internal class MusicRestoreWindowTrace(private val fixture: OfflineWatchFixture, label: String) : AutoCloseable {
    private val output = File(fixture.app.filesDir, "$label-window-trace.json")
    private val samples = JSONArray()
    private val monitor = ActivityLifecycleMonitorRegistry.getInstance()
    private data class Listeners(val preDraw: ViewTreeObserver.OnPreDrawListener, val draw: ViewTreeObserver.OnDrawListener,
        val targetMarker: ColorDrawable?)
    private val watched = IdentityHashMap<Activity, Listeners>()
    private val callback = ActivityLifecycleCallback { activity, stage ->
        record("lifecycle-$stage", activity)
        if (stage in listOf(Stage.CREATED, Stage.STARTED, Stage.RESUMED)) install(activity)
    }

    init {
        fixture.instrumentation.runOnMainSync {
            monitor.addLifecycleCallback(callback)
            listOf(Stage.STARTED, Stage.RESUMED, Stage.PAUSED).forEach { stage ->
                monitor.getActivitiesInStage(stage).forEach(::install)
            }
        }
    }

    private fun record(event: String, activity: Activity) {
        val state = fixture.model.uiState.value
        val artwork = fixture.model.musicPlayback?.state?.value?.item?.thumbnailUrl
        val retained = WatchTransition::class.java.getDeclaredField("musicCover")
            .apply { isAccessible = true }.get(WatchTransition) as? Triple<*, *, *>
        val row = JSONObject().put("event", event).put("elapsedNs", SystemClock.elapsedRealtimeNanos())
            .put("activity", activity.javaClass.simpleName).put("instance", System.identityHashCode(activity))
            .put("focused", activity.hasWindowFocus()).put("mini", fixture.model.uiState.value.mini)
            .put("sourceCoverRetained", WatchTransition.miniRestoreFrame(activity) != null)
            .put("miniBounds", WatchTransition.miniBounds?.toString())
            .put("musicArtwork", artwork).put("stateArtwork", state.artwork)
            .put("retainedMusicCover", WatchTransition.musicCover(state.videoId, artwork.orEmpty()) != null)
            .put("retainedVideoId", retained?.first).put("retainedArtworkUrl", retained?.second)
            .put("retainedBitmapRecycled", (retained?.third as? Bitmap)?.isRecycled)
            .put("origin", WatchTransition.origin(activity.intent)?.toString())
            .put("preparedBackdrop", WatchTransition.hasPreparedBackdrop(activity.intent))
            .put("captureDiagnostics", JSONObject(WatchTransition.videoCaptureDiagnostics))
        if (activity is MusicPlayerActivity) {
            fun value(name: String): Any? = activity.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(activity)
            row.put("restorePictureReady", value("restorePictureReady"))
                .put("gateRegistered", value("restorePreDraw") != null)
                .put("hasRestoreArtwork", (value("restoreArtwork\$delegate") as State<*>).value != null)
        }
        samples.put(row)
    }

    private fun install(activity: Activity) {
        if ((activity !is MusicPlayerActivity && activity !is ContentActivity) || watched.containsKey(activity)) return
        // Yellow identifies a real player surface; cyan identifies the browse page; a cached system preview created before these markers contains neither.
        val marker = ColorDrawable(if (activity is MusicPlayerActivity) Color.YELLOW else Color.CYAN).also {
            activity.window.decorView.overlay.add(it)
        }
        val preDraw = ViewTreeObserver.OnPreDrawListener {
            val decor = activity.window.decorView
            val inset = if (activity is MusicPlayerActivity) 48 else 80
            marker.setBounds(decor.width - inset, decor.height / 2, decor.width - inset + 24, decor.height / 2 + 96)
            record("preDraw", activity)
            true
        }
        val draw = ViewTreeObserver.OnDrawListener { record("draw", activity) }
        watched[activity] = Listeners(preDraw, draw, marker)
        activity.window.decorView.viewTreeObserver.apply {
            addOnPreDrawListener(preDraw)
            addOnDrawListener(draw)
        }
    }

    override fun close() {
        fixture.instrumentation.runOnMainSync {
            monitor.removeLifecycleCallback(callback)
            watched.forEach { (activity, listeners) ->
                listeners.targetMarker?.let(activity.window.decorView.overlay::remove)
                activity.window.decorView.viewTreeObserver.takeIf { it.isAlive }?.apply {
                    removeOnPreDrawListener(listeners.preDraw)
                    removeOnDrawListener(listeners.draw)
                }
            }
            watched.clear()
            output.writeText(samples.toString())
        }
    }
}
