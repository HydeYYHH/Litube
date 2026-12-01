@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.PictureInPictureParams
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.core.PhoneWindow
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.player.PlaybackSession
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage

/** Native system windows and advancing production audio/video, including their return paths. */
@SdkSuppress(minSdkVersion = 31)
class MusicWindowModesAndroidTest {
    @Before fun enterPhoneWindow() = PhoneWindow.enter()
    @After fun exitPhoneWindow() = PhoneWindow.exit()

    @Test fun coverModeContinuesAudioInBackgroundAndReturnsWithoutPreparingAgain() = verify(false)
    @Test fun musicVideoEntersSystemPipAndExpandsWithoutPreparingAgain() = verify(true)

    private fun verify(video: Boolean) {
        OfflineWatchFixture("musicPip001").use { fixture ->
            fixture.instrumentation.runOnMainSync {
                fixture.prefs.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
                fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
                fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUTOPLAY, false)
                fixture.model.startPlaylist(listOf(MusicEntry(MusicKind.SONG, "Music window", fixture.id).queueItem()!!))
            }
            val intent = MusicPlayerActivity.intent(fixture.app).putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
            try { ActivityScenario.launch<MusicPlayerActivity>(intent).use { scenario ->
                lateinit var host: MusicPlayerActivity
                scenario.onActivity { host = it }
                try {
                    fixture.await { host.hasWindowFocus() && fixture.engine.snapshot.value.isPlaying && fixture.model.uiState.value.music != null }
                } catch (failure: AssertionError) {
                    var detail = ""
                    fixture.instrumentation.runOnMainSync {
                        detail = "focus=${host.hasWindowFocus()}, lifecycle=${host.lifecycle.currentState}, " +
                            "finishing=${host.isFinishing}, destroyed=${host.isDestroyed}, task=${host.taskId}, " +
                            "music=${fixture.model.uiState.value.music}, state=${fixture.model.uiState.value}"
                    }
                    DeviceEvidence.captureScene("music-window-entry-failed")
                    DeviceEvidence.writeJson("music-window-entry-failed.json",
                        org.json.JSONObject().put("entry", detail).put("windows", DeviceEvidence.shell("dumpsys window"))
                            .put("input", DeviceEvidence.shell("dumpsys input"))
                            .put("graphics", DeviceEvidence.shell("dumpsys gfxinfo ${fixture.app.packageName}"))
                            .toString())
                    throw AssertionError("Music window entry did not settle: $detail", failure)
                }
                if (video) {
                    fixture.instrumentation.runOnMainSync { fixture.model.onMusicVideoView(true) }
                    fixture.await { surface(host.window.decorView)?.let(fixture.model::hasRenderedFrame) == true }
                }
                val prepares = fixture.engine.mediaPrepareCount
                val position = fixture.engine.snapshot.value.positionMs
                if (video) {
                    fixture.instrumentation.runOnMainSync {
                        assertTrue(host.enterPictureInPictureMode(PictureInPictureParams.Builder().build()))
                    }
                    fixture.await { host.isInPictureInPictureMode && PlaybackSession.inPip.value &&
                        surface(host.window.decorView)?.let(fixture.model::hasRenderedFrame) == true }
                } else {
                    DeviceEvidence.shell("input keyevent KEYCODE_HOME")
                    fixture.await { !host.hasWindowFocus() && !PlaybackSession.inPip.value }
                }
                fixture.await { fixture.engine.snapshot.value.isPlaying && fixture.engine.snapshot.value.positionMs > position + 500 }
                val monitor = fixture.instrumentation.addMonitor(MusicPlayerActivity::class.java.name, null, false)
                try {
                    if (video) expandSystemPip(fixture) else fixture.instrumentation.runOnMainSync {
                        // ActivityScenario may add task flags to its launch Intent; real return paths create a fresh native player Intent.
                        host.startActivity(MusicPlayerActivity.intent(host)
                            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true))
                    }
                    fixture.await {
                        (monitor.lastActivity as? MusicPlayerActivity)?.let { host = it }
                        host.hasWindowFocus() && !host.isInPictureInPictureMode && !PlaybackSession.inPip.value &&
                            fixture.engine.snapshot.value.isPlaying && (if (video) surface(host.window.decorView)?.let(fixture.model::hasRenderedFrame) == true else true)
                    }
                } finally { fixture.instrumentation.removeMonitor(monitor) }
                assertEquals(fixture.id, fixture.engine.snapshot.value.videoId)
                assertEquals(prepares, fixture.engine.mediaPrepareCount)
                assertEquals(video, fixture.model.uiState.value.musicVideoView)
            } } finally {
                fixture.instrumentation.runOnMainSync {
                    val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                    Stage.entries.flatMap { monitor.getActivitiesInStage(it) }
                        .filterIsInstance<MusicPlayerActivity>().distinct().filterNot { it.isDestroyed }
                        .forEach { it.finish() }
                }
            }
        }
    }

    private fun surface(view: View): SurfaceView? {
        if (view is SurfaceView && view.isShown) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) surface(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun expandSystemPip(fixture: OfflineWatchFixture) {
        val automation = fixture.instrumentation.uiAutomation
        val flags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        try {
            val until = SystemClock.elapsedRealtime() + 10_000
            var expanded = false
            while (!expanded && SystemClock.elapsedRealtime() < until) {
                val root = automation.windows.firstOrNull { it.isInPictureInPictureMode }?.root
                expanded = root?.performAction(AccessibilityNodeInfo.ACTION_EXPAND) == true
                if (!expanded) Thread.sleep(50)
            }
            assertTrue("System PiP must expose and accept its expand accessibility action", expanded)
        } finally { automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags } }
    }
}
