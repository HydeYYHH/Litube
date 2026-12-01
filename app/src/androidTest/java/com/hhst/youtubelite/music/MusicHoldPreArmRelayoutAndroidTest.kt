@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import android.graphics.Bitmap
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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
import kotlin.math.abs

class MusicHoldPreArmRelayoutAndroidTest {
    @get:Rule val animations=SystemAnimationsRule()
    @get:Rule val compose=createEmptyComposeRule()
    @Test fun artworkKeepsTheDownAnchorWhenLayoutChangesBeforeTheHoldIsArmed()=exercise(false)
    @Test fun musicVideoKeepsTheDownAnchorWhenLayoutChangesBeforeTheHoldIsArmed()=exercise(true)

    private fun exercise(video:Boolean) {
        OfflineWatchFixture("musicTest01").use { f ->
            f.instrumentation.runOnMainSync { f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY,true) }
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(f.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true)).use { scenario ->
                f.instrumentation.runOnMainSync {
                    f.model.startPlaylist(listOf(MusicEntry(MusicKind.SONG,"Hold relayout",f.id).queueItem("first")!!))
                }
                f.await { f.engine.snapshot.value.isPlaying }
                if(video) {
                    f.instrumentation.runOnMainSync { f.model.onMusicVideoView(true) }
                    compose.waitForIdle()
                    f.await { f.engine.snapshot.value.firstFrameRendered }
                }
                compose.waitForIdle()
                lateinit var activity:MusicPlayerActivity
                scenario.onActivity { activity=it }
                val root=compose.onNodeWithTag("music-player")
                val picture=compose.onNodeWithTag(if(video)"music-video-picture" else "music-cover-artwork")
                val before=picture.fetchSemanticsNode().boundsInRoot
                val origin=root.fetchSemanticsNode().boundsInRoot.topLeft
                val prepares=f.engine.mediaPrepareCount
                val run=InstrumentationRegistry.getArguments().getString("evidenceRun") ?: "unlabelled"
                val prefix="music-pre-arm-$run-${if(video)"video" else "artwork"}"
                val report=JSONObject().put("beforeX",before.center.x).put("beforeY",before.center.y)
                fun capture(label:String) {
                    val bitmap=requireNotNull(f.instrumentation.uiAutomation.takeScreenshot())
                    try { File(f.app.filesDir,"$prefix-$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) } }
                    finally { bitmap.recycle() }
                }
                capture("before")
                var held=false
                compose.mainClock.autoAdvance=false
                try {
                    root.performTouchInput { down(before.center-origin);advanceEventTime(80) };held=true
                    f.instrumentation.runOnMainSync {
                        val content=activity.findViewById<ViewGroup>(android.R.id.content)
                        content.setPadding(content.paddingLeft,content.paddingTop,content.paddingRight,content.paddingBottom+110)
                    }
                    compose.mainClock.advanceTimeByFrame();compose.waitForIdle()
                    val resized=picture.fetchSemanticsNode().boundsInRoot
                    report.put("sourceAfterResizeY",resized.center.y)
                    compose.onNodeWithTag("music-floating-picture").assertDoesNotExist()
                    assertTrue("The source really changed layout before hold recognition",abs(resized.center.y-before.center.y)>20f)
                    root.performTouchInput { advanceEventTime(650) }
                    compose.mainClock.advanceTimeBy(650);compose.waitForIdle()
                    val floating=compose.onNodeWithTag("music-floating-picture").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    report.put("heldX",floating.center.x).put("heldY",floating.center.y).put("prepareDelta",f.engine.mediaPrepareCount-prepares)
                    capture("held")
                    assertEquals("A layout change during recognition must preserve the DOWN anchor",before.center.y,floating.center.y,2f)
                    assertEquals(before.center.x,floating.center.x,2f)
                    root.performTouchInput { moveBy(Offset(-100f,250f),100) }
                    compose.mainClock.advanceTimeByFrame();compose.waitForIdle()
                    val moved=compose.onNodeWithTag("music-floating-picture").fetchSemanticsNode().boundsInRoot
                    report.put("movedX",moved.center.x).put("movedY",moved.center.y)
                    assertEquals(-100f,moved.center.x-floating.center.x,2f)
                    assertEquals(250f,moved.center.y-floating.center.y,2f)
                    assertEquals(prepares,f.engine.mediaPrepareCount)
                    report.put("passed",true)
                } finally {
                    File(f.app.filesDir,"$prefix.json").writeText(report.toString())
                    if(held)root.performTouchInput { cancel() }
                    compose.mainClock.advanceTimeBy(650);compose.mainClock.autoAdvance=true
                }
            }
        }
    }
}
