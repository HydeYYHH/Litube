@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine

import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.player.service.PlaybackService
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.watch.WatchActivity
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaybackMediaCardPathsAndroidTest {
    @Test fun videoMusicAndShortsCardsRestoreTheirOwnNativePlayerWithoutPreparingAgain() {
        val rows = JSONArray()
        for ((index, target) in listOf(WatchActivity::class.java, MusicPlayerActivity::class.java, ShortsActivity::class.java).withIndex()) {
            OfflineWatchFixture("mediaCard01", audioBitrates = listOf(128_000, 64_000)).use { f ->
                val activities = mutableListOf<Activity>()
                val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                val callback = ActivityLifecycleCallback { activity, stage -> if (stage == Stage.CREATED) activities += activity }
                f.instrumentation.runOnMainSync {
                    monitor.addLifecycleCallback(callback)
                    f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
                    f.prefs.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
                }
                var bound = false
                var service: PlaybackService? = null
                var pending: PendingIntent? = null
                val connected = CountDownLatch(1)
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        service = (binder as PlaybackService.LocalBinder).getService()
                        connected.countDown()
                    }
                    override fun onServiceDisconnected(name: ComponentName?) = Unit
                }
                try {
                    PlaybackCatalogFixture(f).use {
                        ActivityScenario.launch<HomeActivity>(Intent(f.app, HomeActivity::class.java)).use { scenario ->
                            lateinit var home: HomeActivity
                            scenario.onActivity { home = it }
                            f.await { home.hasWindowFocus() }
                            f.instrumentation.runOnMainSync {
                                val intent = when (target) {
                                    MusicPlayerActivity::class.java -> {
                                        f.model.startPlaylist(listOf(MusicEntry(MusicKind.SONG, "Card song", f.id).queueItem("card")!!))
                                        MusicPlayerActivity.intent(home)
                                    }
                                    ShortsActivity::class.java -> ShortsActivity.intent(home, f.id)
                                    else -> WatchActivity.intent(home, f.id)
                                }
                                home.startActivity(intent)
                            }
                            fun foreground() = monitor.getActivitiesInStage(Stage.RESUMED).firstOrNull { target.isInstance(it) && it.hasWindowFocus() }
                            f.await("$target first playback") {
                                foreground() != null && f.engine.snapshot.value.isPlaying &&
                                    if (target == MusicPlayerActivity::class.java) f.engine.snapshot.value.diagnostics.audioCodec != null
                                    else foreground()?.let { surface(it.window.decorView) }?.let(f.model::hasRenderedFrame) == true
                            }
                            f.instrumentation.runOnMainSync {
                                bound = f.app.bindService(Intent(f.app, PlaybackService::class.java), connection, Context.BIND_AUTO_CREATE)
                            }
                            assertTrue(bound)
                            assertTrue(connected.await(10, TimeUnit.SECONDS))
                            f.instrumentation.runOnMainSync {
                                home.startActivity(Intent(home, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                            }
                            f.await { home.hasWindowFocus() }
                            val prepares = f.engine.mediaPrepareCount
                            val started = SystemClock.elapsedRealtimeNanos()
                            f.instrumentation.runOnMainSync {
                                val intent = PlaybackService::class.java.getDeclaredMethod("resumeIntent").apply { isAccessible = true }
                                    .invoke(requireNotNull(service)) as Intent
                                assertEquals(target.name, intent.component!!.className)
                                pending = PendingIntent.getActivity(f.app, 900 + index, intent,
                                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                                pending!!.send()
                            }
                            f.await("$target card restore") {
                                foreground() != null && f.engine.snapshot.value.videoId == f.id && f.engine.snapshot.value.isPlaying &&
                                    if (target == MusicPlayerActivity::class.java) !f.model.uiState.value.mini
                                    else foreground()?.let { surface(it.window.decorView) }?.let(f.model::hasRenderedFrame) == true
                            }
                            assertEquals("Card restore must retain the prepared source", prepares, f.engine.mediaPrepareCount)
                            rows.put(JSONObject().put("path", "card.${target.simpleName}").put("prepares", 0)
                                .put("elapsedMs", (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0))
                        }
                    }
                } finally {
                    f.instrumentation.runOnMainSync {
                        pending?.cancel()
                        f.model.onMiniClose()
                        if (bound) f.app.unbindService(connection)
                        monitor.removeLifecycleCallback(callback)
                        activities.asReversed().forEach { if (!it.isDestroyed) it.finish() }
                    }
                    File(f.app.filesDir, "playback-media-card-matrix.json").writeText(JSONObject()
                        .put("paths", rows).put("complete", rows.length() == 3).toString())
                }
            }
        }
        assertEquals(3, rows.length())
    }

    private fun surface(view: View): SurfaceView? {
        if (view is SurfaceView && view.isShown) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) surface(view.getChildAt(i))?.let { return it }
        return null
    }
}
