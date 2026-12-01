@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import com.hhst.youtubelite.player.engine.PlaybackUiActions
import com.hhst.youtubelite.watch.WatchActivity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual windows and pointer input; Song/Video presentation never fabricates content metadata. */
class MixedMusicPresentationAndroidTest {
    @get:Rule val animations = SystemAnimationsRule()
    @Test fun songModeSwipesAcrossOrdinaryVideoWithoutOpeningAnotherPlayer() = exercise(false)
    @Test fun videoModeSwipesAcrossOrdinaryVideoWithoutOpeningAnotherPlayer() = exercise(true)

    private fun exercise(video: Boolean) {
        OfflineWatchFixture("musicTest01").use { f ->
            ActivityScenario.launch<HomeActivity>(Intent(f.app, HomeActivity::class.java)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)).use { scenario ->
                lateinit var home: HomeActivity
                scenario.onActivity { home = it }
                f.await { home.hasWindowFocus() }
                val watch = f.instrumentation.addMonitor(WatchActivity::class.java.name, null, false)
                val player = f.instrumentation.addMonitor(MusicPlayerActivity::class.java.name, null, false)
                var host: MusicPlayerActivity? = null
                try {
                    f.instrumentation.runOnMainSync {
                        f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
                        f.prefs.setEnabled(PreferenceKeys.MUSIC_AUTOPLAY, false)
                        f.model.startPlaylist(listOf(
                            MusicEntry(MusicKind.SONG, "First song", "musicTest01").queueItem("song-a")!!,
                            QueueItem("musicTest02", title = "Ordinary video", entryId = "plain-b"),
                            MusicEntry(MusicKind.SONG, "Last song", "musicTest01").queueItem("song-c")!!))
                        home.startActivity(MusicPlayerActivity.intent(home)
                            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true))
                    }
                    host = requireNotNull(player.waitForActivityWithTimeout(10_000)) as MusicPlayerActivity
                    val activity = requireNotNull(host)
                    f.await { activity.hasWindowFocus() && f.engine.snapshot.value.isPlaying &&
                        PlaybackUiActions.hasTextAction(f.app.getString(R.string.music_video)) }
                    if (video) {
                        f.instrumentation.runOnMainSync { assertTrue(PlaybackUiActions.clickText(f.app.getString(R.string.music_video))) }
                        f.await { f.model.uiState.value.musicVideoView && f.engine.snapshot.value.firstFrameRendered }
                    }
                    for ((entry,forward) in listOf("plain-b" to true,"song-c" to true,"plain-b" to false)) {
                        SystemClock.sleep(400)
                        swipe(f,activity,forward)
                        f.await { f.model.uiState.value.queueEntryId == entry && f.engine.snapshot.value.isPlaying }
                        if (video) f.await { f.engine.snapshot.value.firstFrameRendered }
                        assertTrue("Continuous mixed queue playback keeps the same Music Activity", activity.hasWindowFocus() && !activity.isFinishing)
                        assertEquals("No Watch activity may be opened by a music track swipe", 0, watch.hits)
                        assertTrue(f.model.uiState.value.isMusicPlayer)
                        assertEquals(video,f.model.uiState.value.musicVideoView)
                        if (entry == "plain-b") {
                            assertNull(f.model.uiState.value.music)
                            assertNull(f.model.uiState.value.queueItems.single { it.entryId == entry }.music)
                        }
                    }
                    f.instrumentation.runOnMainSync { f.model.openVideo("musicTest02") }
                    f.await { watch.hits > 0 && !f.model.uiState.value.isMusicPlayer }
                    assertNull("Explicit ordinary-video entry leaves Music navigation", f.model.previewMusicNeighbor(true))
                } finally {
                    f.instrumentation.runOnMainSync {
                        (watch.lastActivity as? WatchActivity)?.takeUnless { it.isDestroyed }?.finish()
                        host?.takeUnless { it.isDestroyed }?.finish()
                    }
                    f.instrumentation.removeMonitor(player)
                    f.instrumentation.removeMonitor(watch)
                }
            }
        }
    }

    private fun swipe(f: OfflineWatchFixture, host: MusicPlayerActivity, forward: Boolean) {
        var width=0;var height=0
        f.instrumentation.runOnMainSync { width=host.window.decorView.width;height=host.window.decorView.height }
        // The full-page region outside the cover/seekbar, with no long press.
        val x=width*.08f;val y=height*(if(forward) .68f else .36f)
        val dy=height*.29f*(if(forward) -1 else 1)
        val before=f.model.uiState.value.queueEntryId
        val down=SystemClock.uptimeMillis()
        fun send(action:Int,py:Float) {
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,py,0)
            try { f.instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN,y)
        try {
            repeat(12) { send(MotionEvent.ACTION_MOVE,y+dy*(it+1)/12);SystemClock.sleep(16) }
            assertEquals("The actual queue changes only when the full-page drag commits",before,f.model.uiState.value.queueEntryId)
        } finally { send(MotionEvent.ACTION_UP,y+dy) }
    }
}
