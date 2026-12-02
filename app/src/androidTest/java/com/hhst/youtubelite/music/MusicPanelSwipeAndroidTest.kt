@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import androidx.compose.ui.geometry.Offset
import android.view.View
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Production music sheet with its real pager, scrollable queue and long-press reorder together. */
class MusicPanelSwipeAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun queueAndRelatedFollowHorizontalDragsAndQueueStillReordersVertically() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val items = listOf("first", "second", "third").mapIndexed { i, entry ->
                MusicEntry(MusicKind.SONG, "Panel song $i", if (i == 0) fixture.id else "musicTest02").queueItem(entry)!!
            }
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)).use { scenario ->
                var rtl = false
                scenario.onActivity { rtl = it.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL }
                val direction = if (rtl) 1f else -1f
                fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(items) }
                compose.waitForIdle()
                fixture.await { fixture.engine.snapshot.value.isPlaying }
                compose.onNodeWithTag("music-open-lyrics").assertDoesNotExist()
                compose.onAllNodesWithText(fixture.app.getString(R.string.music_lyrics)).assertCountEquals(1)
                compose.onNodeWithTag("music-open-queue").performClick()
                compose.waitForIdle()
                compose.onNodeWithTag("music-panel-tab-0").assertIsSelected()
                val pager = compose.onNodeWithTag("music-panel-pager")
                val list = compose.onNodeWithTag("queue-list")
                val original = list.fetchSemanticsNode().positionInRoot.x
                var held = false
                try {
                    pager.performTouchInput { down(Offset(width*(if (rtl) .15f else .85f), height*.55f)); moveBy(Offset(width*.25f*direction,0f),120) }
                    held = true
                    compose.waitForIdle()
                    val moved = list.fetchSemanticsNode().positionInRoot.x
                    assertTrue("The queue body must move before release", (moved - original) * direction > 40f)
                    compose.onNodeWithTag("music-panel-tab-0").assertIsSelected()
                    pager.performTouchInput { moveBy(Offset(width*.4f*direction,0f),120); up() }
                    held = false
                    compose.waitForIdle()
                    compose.onNodeWithTag("music-panel-tab-2").assertIsSelected()
                } finally { if (held) pager.performTouchInput { cancel() } }
                pager.performTouchInput { if (rtl) swipeLeft() else swipeRight() }
                compose.waitForIdle()
                compose.onNodeWithTag("music-panel-tab-0").assertIsSelected()
                val row = compose.onNodeWithTag("queue-row-second")
                val height = row.fetchSemanticsNode().boundsInRoot.height
                // The held queue intentionally requests frames for edge scrolling; advance them explicitly so Espresso does not wait for an active gesture to become idle.
                compose.mainClock.autoAdvance = false
                row.performTouchInput { down(center); moveBy(Offset.Zero,650) }
                held = true
                try {
                    compose.mainClock.advanceTimeBy(700)
                    compose.waitForIdle()
                    row.performTouchInput { moveBy(Offset(0f,height*1.2f),200) }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                    row.performTouchInput { up() }
                    held = false
                    compose.mainClock.advanceTimeBy(500)
                    compose.waitForIdle()
                } finally {
                    if (held) row.performTouchInput { cancel() }
                    compose.mainClock.autoAdvance = true
                }
                val queue = GlobalContext.get().get<QueueRepository>()
                assertEquals(listOf("first","third","second"),queue.state.value.items.map { it.entryId })
                assertEquals("first",fixture.model.uiState.value.queueEntryId)
                compose.onNodeWithTag("music-panel-tab-0").assertIsSelected()
            }
        }
    }
}
