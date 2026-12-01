package com.hhst.youtubelite.player.surface

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.player.PlayerUiState
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.readMotionScale
import com.hhst.youtubelite.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class FullscreenSheetPredictiveBackAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<PlayerTestActivity>()

    @Test fun moreQueueAndChaptersFollowBackCancelAndCommitExactlyOnce() {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        var sheet by mutableStateOf<PlayerSheet?>(null)
        var closes = 0
        var parentBacks = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent { AppTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f) {
                    BackHandler { parentBacks++ }
                    Box(Modifier.requiredSize(320.dp, 560.dp)) {
                        PlayerSheetHost(sheet, PlayerUiState(fullscreen = true, visible = true),
                            remember { mutableStateOf(0L) }, proxyActions("PredictiveSheet"),
                            { closes++; sheet = null }, {}, { sheet = it })
                    }
                }
            } }
            listOf(PlayerSheet.More, PlayerSheet.Queue, PlayerSheet.Chapters).forEachIndexed { index, page ->
                compose.runOnIdle { sheet = page }
                compose.mainClock.advanceTimeBy(1_000)
                val original = handleTop()
                start()
                progress(.25f)
                val quarter = handleTop()
                compose.mainClock.advanceTimeByFrame()
                val nextTop = handleTop()
                assertTrue("$page must move before Back commits: top=$original->$quarter, next=$nextTop",
                    quarter > original + 8f)
                progress(.6f)
                val held = handleTop()
                assertEquals("$page must follow system progress", (quarter - original) * 2.4f,
                    held - original, 2f)
                compose.mainClock.advanceTimeBy(500)
                assertEquals("Native entry must not animate over held Back", held, handleTop(), 1f)
                cancel()
                compose.mainClock.advanceTimeBy(1_000)
                assertEquals(original, handleTop(), 1f)
                assertEquals(index, closes)
                assertEquals(0, parentBacks)

                start()
                progress(.7f)
                val beforeCommit = handleTop()
                compose.runOnIdle {
                    compose.activity.onBackPressedDispatcher.onBackPressed()
                    compose.activity.onBackPressedDispatcher.onBackPressed()
                }
                compose.mainClock.advanceTimeByFrame()
                assertTrue("Commit must continue down from the current picture", handleTop() >= beforeCommit - 1f)
                compose.mainClock.advanceTimeBy(300)
                compose.onNodeWithTag("player-sheet-handle", useUnmergedTree = true).assertDoesNotExist()
                assertEquals(index + 1, closes)
                assertEquals(0, parentBacks)
            }
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun cancellingBackDuringNativeEntryRestoresTheSheetAndItsScrim() {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        var open by mutableStateOf(true)
        var closes = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent { AppTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f) {
                    Box(Modifier.requiredSize(320.dp, 560.dp).background(Color.White).testTag("fullscreen-sheet-host")) {
                        if (open) FullscreenPlayerSheet({ closes++; open = false }) {
                            Box(Modifier.fillMaxWidth().height(160.dp))
                        }
                    }
                }
            } }
            compose.mainClock.advanceTimeBy(1_000)
            val expanded = handleTop()
            val expandedScrim = scrimRed()
            // Establish the final position from the real sheet, then dispose it before interrupting a fresh native entry of the same content.
            compose.runOnIdle { open = false }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.onNodeWithTag("player-sheet-handle", useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle { open = true }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            val hostBottom = compose.onNodeWithTag("fullscreen-sheet-host").fetchSemanticsNode().boundsInRoot.bottom
            var entering = handleTop()
            var entryFrames = 0
            // Interrupt a visible portion of the 300 ms native entry, not its first subpixel.
            while (hostBottom - entering < 20f && entryFrames < 24) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                entering = handleTop()
                entryFrames++
            }
            assertTrue("Native entry must be visibly open: bottom=$hostBottom, entering=$entering, frames=$entryFrames",
                hostBottom - entering >= 20f)
            assertTrue("The fresh native entry must still be in flight: expanded=$expanded, entering=$entering",
                entering > expanded + 8f)
            start()
            progress(.5f)
            val held = handleTop()
            compose.mainClock.advanceTimeByFrame()
            val nextTop = handleTop()
            assertTrue("Back must move an unfinished native entry immediately: top=$entering->$held, next=$nextTop",
                held > entering + 2f)
            assertTrue("The fixed scrim must lighten with the gesture", scrimRed() > expandedScrim + .08f)
            compose.mainClock.advanceTimeBy(500)
            assertEquals(held, handleTop(), 1f)
            assertEquals(0, closes)
            cancel()
            // The native entry starts after the gesture's return is observed, so finish the return first.
            compose.mainClock.advanceTimeBy(240)
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(400)
            compose.waitForIdle()
            val restored = handleTop()
            assertEquals("Cancellation must restore the expanded sheet: entering=$entering, held=$held, restored=$restored",
                expanded, restored, 1f)
            assertEquals(expandedScrim, scrimRed(), .02f)
            assertEquals(0, closes)
            start()
            progress(.8f)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(300)
            compose.onNodeWithTag("player-sheet-handle", useUnmergedTree = true).assertDoesNotExist()
            assertEquals(1, closes)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun reducedMotionRemainsStillOnProgressAndCancelThenCommitsOnce() {
        var open by mutableStateOf(true)
        var closes = 0
        compose.setContent { AppTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 0f) {
                Box(Modifier.requiredSize(320.dp, 560.dp)) {
                    if (open) FullscreenPlayerSheet({ closes++; open = false }) {
                        Box(Modifier.fillMaxWidth().height(160.dp))
                    }
                }
            }
        } }
        val original = handleTop()
        start()
        progress(.75f)
        assertEquals(original, handleTop(), 0f)
        cancel()
        assertEquals(original, handleTop(), 0f)
        assertEquals(0, closes)
        start()
        progress(.75f)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("player-sheet-handle", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(1, closes)
    }

    private fun handleTop() = compose.onNodeWithTag("player-sheet-handle", useUnmergedTree = true)
        .fetchSemanticsNode().boundsInRoot.top

    private fun scrimRed() = compose.onNodeWithTag("fullscreen-sheet-host").captureToImage().toPixelMap()[10, 10].red

    private fun start() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackStarted(event(0f)) }
        compose.waitForIdle()
    }

    private fun progress(fraction: Float) {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackProgressed(event(fraction)) }
        compose.waitForIdle()
    }

    private fun cancel() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        compose.waitForIdle()
    }

    private fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)
}
