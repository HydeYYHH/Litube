@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music
import android.graphics.Bitmap.CompressFormat.PNG

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import com.hhst.youtubelite.music.presentation.MusicPlaybackState
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow

class MusicPageFeedbackShiftAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun lateDetailsFailureKeepsTheHeldPageAtTheFinger() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val first=MusicEntry(MusicKind.SONG,"First full page",fixture.id).queueItem("first")!!
            val second=MusicEntry(MusicKind.SONG,"Second full page","musicTest02").queueItem("second")!!
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true)).use { scenario ->
                var held=false
                val report=org.json.JSONObject().put("diagnosticOnly",true).put("expectedTranslationPx",-300)
                val host=compose.onNodeWithTag("music-player")
                try {
                    fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(listOf(first,second)) }
                    val playback=requireNotNull(fixture.model.musicPlayback)
                    fixture.await { fixture.model.uiState.value.queueEntryId=="first" && fixture.engine.snapshot.value.isPlaying &&
                        playback.state.value.item?.entryId=="first" && !playback.state.value.loading }
                    @Suppress("UNCHECKED_CAST")
                    val details=playback.javaClass.getDeclaredField("_state").apply { isAccessible=true }.get(playback)
                        as MutableStateFlow<MusicPlaybackState>
                    fixture.instrumentation.runOnMainSync { details.value=details.value.copy(failed=false,extensionFailed=false) }
                    compose.waitForIdle()
                    val title=compose.onNodeWithTag("music-track-title")
                    val controls=compose.onNodeWithTag("music-transport-controls")
                    val titleBefore=title.fetchSemanticsNode().boundsInRoot.center.y
                    val controlsBefore=controls.fetchSemanticsNode().boundsInRoot.center.y
                    val rect=host.fetchSemanticsNode().boundsInRoot
                    val point=Offset(rect.width*.08f,rect.height*.65f)
                    val prepares=fixture.engine.mediaPrepareCount
                    host.performTouchInput { down(point);advanceEventTime(80);moveTo(point-Offset(0f,300f)) }
                    held=true
                    compose.waitForIdle()
                    val heldBefore=title.fetchSemanticsNode().boundsInRoot.center.y
                    fixture.instrumentation.runOnMainSync { details.value=details.value.copy(failed=true) }
                    compose.waitForIdle()
                    val titleAfter=title.fetchSemanticsNode().boundsInRoot.center.y
                    val controlsAfter=controls.fetchSemanticsNode().boundsInRoot.center.y
                    report.put("titleBefore",titleBefore).put("heldBeforeFailure",heldBefore)
                        .put("titleAfter",titleAfter).put("controlsBefore",controlsBefore).put("controlsAfter",controlsAfter)
                        .put("failureVisible",playback.state.value.failed).put("prepareDelta",fixture.engine.mediaPrepareCount-prepares)
                        .put("extraTitleMovementPx",titleAfter-heldBefore)
                    assertEquals(titleBefore-300f,heldBefore,2f)
                    assertTrue(playback.state.value.failed)
                    assertEquals(titleBefore-300f,titleAfter,2f)
                    assertEquals(controlsBefore-300f,controlsAfter,2f)
                    assertEquals(0,fixture.engine.mediaPrepareCount-prepares)
                    assertEquals("first",fixture.model.uiState.value.queueEntryId)
                } finally {
                    if(held) {
                        fixture.instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                            File(fixture.app.filesDir,"music-feedback-shift.png").outputStream().use {
                                bitmap.compress(PNG,100,it)
                            };bitmap.recycle()
                        }
                        host.performTouchInput { cancel() }
                    }
                    File(fixture.app.filesDir,"music-feedback-shift.json").writeText(report.toString())
                    fixture.instrumentation.runOnMainSync { fixture.model.stopPlayback();fixture.engine.stop() }
                    scenario.onActivity { it.finishAndRemoveTask() }
                }
            }
        }
    }
}
