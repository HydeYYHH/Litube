package com.hhst.youtubelite.ui.design

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class PredictiveDismissAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun sidePanelTracksCancellationAndOneCommit() = checkPanel(bottom = false)

    @Test fun bottomPanelTracksCancellationAndOneCommit() = checkPanel(bottom = true)

    @Test fun rtlPanelTracksInTheOppositeDirection() = checkPanel(bottom = false, rtl = true)

    private fun checkPanel(bottom: Boolean, rtl: Boolean = false) {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        var open by mutableStateOf(true)
        var closes = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                AppTheme {
                    CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f,
                        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        Box(Modifier.requiredSize(320.dp, 560.dp), contentAlignment = Alignment.Center) {
                            if (open) PanelTransition(bottom, { closes++; open = false }) { motion, _ ->
                                Box(Modifier.size(160.dp).then(motion).testTag("predictive-panel"))
                            }
                        }
                    }
                }
            }
            compose.mainClock.advanceTimeBy(240)
            val original = panelPosition(bottom)
            start(rtl)
            progress(.4f, rtl)
            val direction = if (rtl && !bottom) -1f else 1f
            assertEquals(original + direction * 64f, panelPosition(bottom), 1f)
            compose.mainClock.advanceTimeBy(240)
            assertEquals("Entry must not animate over the held gesture", original + direction * 64f, panelPosition(bottom), 1f)
            cancel()
            compose.mainClock.advanceTimeBy(240)
            assertEquals(original, panelPosition(bottom), 1f)
            assertEquals(0, closes)

            start(rtl)
            progress(.75f, rtl)
            val beforeCommit = panelPosition(bottom)
            compose.runOnIdle {
                compose.activity.onBackPressedDispatcher.onBackPressed()
                compose.activity.onBackPressedDispatcher.onBackPressed()
            }
            compose.mainClock.advanceTimeByFrame()
            val afterCommit = panelPosition(bottom)
            assertTrue("Completion must continue from the current gesture position",
                (afterCommit - beforeCommit) * direction >= -1f)
            compose.mainClock.advanceTimeBy(200)
            compose.onNodeWithTag("predictive-panel").assertDoesNotExist()
            assertEquals(1, closes)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun backDuringEntryDoesNotCompeteWithTheEntryAnimation() {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        var closes = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                AppTheme { CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f) {
                    Box(Modifier.requiredSize(320.dp, 560.dp), contentAlignment = Alignment.Center) {
                        PanelTransition(true, { closes++ }) { motion, _ ->
                            Box(Modifier.size(160.dp).then(motion).testTag("predictive-panel"))
                        }
                    }
                } }
            }
            compose.mainClock.advanceTimeBy(48)
            val entering = panelPosition(true)
            assertTrue(entering > 200f)
            start()
            progress(.5f)
            val held = panelPosition(true)
            assertEquals((entering + 360f) / 2f, held, 1f)
            compose.mainClock.advanceTimeBy(240)
            assertEquals(held, panelPosition(true), 1f)
            cancel()
            compose.mainClock.advanceTimeBy(240)
            assertEquals(200f, panelPosition(true), 1f)
            assertEquals(0, closes)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun searchScrimFollowsBackAndCancellationKeepsItsInputFocused() {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        var open by mutableStateOf(true)
        var closes = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                AppTheme { CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f,
                    LocalSoftwareKeyboardController provides null) {
                    Box(Modifier.requiredSize(320.dp, 560.dp).background(Color.White).testTag("predictive-host")) {
                        if (open) SearchPanel("", emptyList(), {}, {}, { closes++; open = false }, {})
                    }
                } }
            }
            compose.mainClock.advanceTimeBy(240)
            val initial = scrimRed()
            start()
            progress(.5f)
            assertTrue("The search scrim must lighten before Back commits", scrimRed() > initial + .05f)
            assertEquals(0, closes)
            cancel()
            compose.mainClock.advanceTimeBy(240)
            assertEquals(initial, scrimRed(), .02f)
            compose.onNodeWithTag("search-input").assertIsFocused()
            start()
            progress(.75f)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(200)
            compose.onNodeWithTag("search-overlay").assertDoesNotExist()
            assertEquals(1, closes)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun menuGestureClosesOnlyTheMenuBeforeItsParent() {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        var menuOpen by mutableStateOf(true)
        var menuCloses = 0
        var parentCloses = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                AppTheme { CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f) {
                    BackHandler { parentCloses++ }
                    Box(Modifier.requiredSize(320.dp, 560.dp)) {
                        if (menuOpen) MenuBottomSheet(listOf(MenuSheetItem(null, "Action")),
                            { menuCloses++; menuOpen = false }, {})
                    }
                } }
            }
            compose.mainClock.advanceTimeBy(240)
            val original = menuTop()
            start()
            progress(.5f)
            assertTrue(menuTop() > original + 10f)
            cancel()
            compose.mainClock.advanceTimeBy(240)
            assertEquals(original, menuTop(), 1f)
            assertEquals(0, menuCloses)
            assertEquals(0, parentCloses)
            start()
            progress(.75f)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(200)
            compose.onNodeWithTag("video-menu").assertDoesNotExist()
            assertEquals(1, menuCloses)
            assertEquals(0, parentCloses)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            assertEquals(1, parentCloses)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun reducedMotionStaysStillUntilCommitAndCancellationDoesNotDismiss() {
        var open by mutableStateOf(true)
        var closes = 0
        compose.setContent {
            AppTheme { CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 0f) {
                Box(Modifier.requiredSize(320.dp, 560.dp), contentAlignment = Alignment.Center) {
                    if (open) PanelTransition(false, { closes++; open = false }) { motion, _ ->
                        Box(Modifier.size(160.dp).then(motion).testTag("predictive-panel"))
                    }
                }
            } }
        }
        val original = panelPosition(false)
        start()
        progress(.75f)
        assertEquals(original, panelPosition(false), 0f)
        cancel()
        assertEquals(original, panelPosition(false), 0f)
        assertEquals(0, closes)
        start()
        progress(.75f)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("predictive-panel").assertDoesNotExist()
        assertEquals(1, closes)
    }

    private fun panelPosition(bottom: Boolean): Float =
        compose.onNodeWithTag("predictive-panel").fetchSemanticsNode().boundsInRoot.let { if (bottom) it.top else it.left }

    private fun menuTop() = compose.onNodeWithTag("video-menu").fetchSemanticsNode().boundsInRoot.top

    private fun scrimRed(): Float {
        compose.waitForIdle()
        return compose.onNodeWithTag("predictive-host").captureToImage().toPixelMap()[10, 400].red
    }

    private fun start(rtl: Boolean = false) {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackStarted(event(0f, rtl)) }
        compose.waitForIdle()
    }

    private fun progress(value: Float, rtl: Boolean = false) {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackProgressed(event(value, rtl)) }
        compose.waitForIdle()
    }

    private fun cancel() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        compose.waitForIdle()
    }

    private fun event(progress: Float, rtl: Boolean) = BackEventCompat(0f, 0f, progress,
        if (rtl) BackEventCompat.EDGE_RIGHT else BackEventCompat.EDGE_LEFT)
}
