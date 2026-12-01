@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Reproduce a delayed navigation-bar reveal before hold intent is armed. */
class MusicHoldInsetsAndroidTest {
    @get:Rule val animations=SystemAnimationsRule()
    @get:Rule val compose=createEmptyComposeRule()

    @Test fun revealingNavigationBarsDuringTheHoldDoesNotShiftTheGrabbedArtwork() {
        OfflineWatchFixture("musicTest01").use { f ->
            f.instrumentation.runOnMainSync {
                f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY,true)
                f.model.startPlaylist(listOf(MusicEntry(MusicKind.SONG,"Hold anchor",f.id).queueItem("first")!!))
            }
            // Before a playback host exists, background-disabled playback remains paused; prepare metadata first, then verify real output after the host resumes.
            f.await { f.engine.snapshot.value.prepared }
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(f.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true)).use { scenario ->
                lateinit var activity:MusicPlayerActivity
                scenario.onActivity { activity=it }
                f.instrumentation.runOnMainSync { f.engine.play() }
                f.await { f.engine.snapshot.value.isPlaying }
                val type=WindowInsetsCompat.Type.navigationBars()
                val controller=WindowInsetsControllerCompat(activity.window,activity.window.decorView)
                var normalBottom=0
                f.instrumentation.runOnMainSync {
                    normalBottom=requireNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView)).getInsetsIgnoringVisibility(type).bottom
                    controller.hide(type)
                }
                assertTrue("This portrait device must have a navigation inset",normalBottom>0)
                f.await(message="Navigation inset is completely hidden") {
                    ViewCompat.getRootWindowInsets(activity.window.decorView)?.getInsets(type)?.bottom==0
                }
                compose.waitForIdle()
                val root=compose.onNodeWithTag("music-player")
                val picture=compose.onNodeWithTag("music-cover-artwork")
                val before=picture.fetchSemanticsNode().boundsInRoot
                val host=root.fetchSemanticsNode().boundsInRoot
                val prepares=f.engine.mediaPrepareCount
                val report=JSONObject().put("navigationBottomPx",normalBottom).put("beforeCenterY",before.center.y)
                val run=InstrumentationRegistry.getArguments().getString("evidenceRun") ?: "unlabelled"
                val prefix="music-hold-insets-$run"
                fun capture(label:String) {
                    val bitmap=requireNotNull(f.instrumentation.uiAutomation.takeScreenshot())
                    try { File(f.app.filesDir,"$prefix-$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) } }
                    finally { bitmap.recycle() }
                }
                capture("before")
                var held=false
                compose.mainClock.autoAdvance=false
                try {
                    root.performTouchInput { down(before.center-host.topLeft);advanceEventTime(100) }
                    held=true
                    f.instrumentation.runOnMainSync { controller.show(type) }
                    f.await(message="Navigation inset finishes revealing") {
                        ViewCompat.getRootWindowInsets(activity.window.decorView)?.getInsets(type)?.bottom==normalBottom
                    }
                    compose.mainClock.advanceTimeByFrame();compose.waitForIdle()
                    report.put("sourceCenterAfterRevealY",picture.fetchSemanticsNode().boundsInRoot.center.y)
                    root.performTouchInput { advanceEventTime(650) }
                    compose.mainClock.advanceTimeBy(650);compose.waitForIdle()
                    val floating=compose.onNodeWithTag("music-floating-picture").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    report.put("heldCenterY",floating.center.y).put("heldCenterX",floating.center.x)
                        .put("beforeCenterX",before.center.x).put("prepareDelta",f.engine.mediaPrepareCount-prepares)
                    capture("held")
                    assertEquals("System-bar reveal must not change the held artwork's vertical anchor",before.center.y,floating.center.y,2f)
                    assertEquals(before.center.x,floating.center.x,2f)
                    assertEquals(prepares,f.engine.mediaPrepareCount)
                    report.put("passed",true)
                } finally {
                    File(f.app.filesDir,"$prefix.json").writeText(report.toString())
                    if(held)root.performTouchInput { cancel() }
                    compose.mainClock.advanceTimeBy(650);compose.mainClock.autoAdvance=true
                    f.instrumentation.runOnMainSync { controller.show(type) }
                }
            }
        }
    }
}
