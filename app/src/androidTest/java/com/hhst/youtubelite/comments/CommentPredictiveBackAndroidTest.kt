package com.hhst.youtubelite.comments.presentation

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.comments.domain.CommentAction
import com.hhst.youtubelite.comments.domain.CommentAuthor
import com.hhst.youtubelite.comments.domain.CommentThread
import com.hhst.youtubelite.comments.domain.CommentsContent
import com.hhst.youtubelite.comments.domain.CommentsOverlay
import com.hhst.youtubelite.comments.domain.CommentsUiState
import com.hhst.youtubelite.ui.design.AppTheme
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.readMotionScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class CommentPredictiveBackAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactPanelTracksCancelsAndCompletesOneExit() {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        var open by mutableStateOf(true)
        var closes = 0
        var parentBacks = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                AppTheme { CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f) {
                    BackHandler { parentBacks++ }
                    if (open) CommentsPanel(emptyState(), "0", {}, { closes++; open = false },
                        Modifier.requiredSize(390.dp, 844.dp), sheetTopOverride = 100f)
                } }
            }
            compose.mainClock.advanceTimeBy(240)
            val original = panelBounds()
            start()
            progress(.25f)
            assertEquals(original.top + original.height * .25f, panelBounds().top, 1f)
            progress(.6f)
            assertEquals(original.top + original.height * .6f, panelBounds().top, 1f)
            compose.mainClock.advanceTimeBy(240)
            assertEquals("An old entry animation must not overwrite the held gesture",
                original.top + original.height * .6f, panelBounds().top, 1f)
            cancel()
            compose.mainClock.advanceTimeBy(800)
            assertEquals(original.top, panelBounds().top, 1f)
            assertEquals(0, closes)
            start()
            progress(.75f)
            val beforeCommit = panelBounds().top
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeByFrame()
            assertTrue("Commit must continue from the visible gesture position", panelBounds().top >= beforeCommit - 1f)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(200)
            compose.onNodeWithTag("comments-panel").assertDoesNotExist()
            assertEquals(1, closes)
            assertEquals(0, parentBacks)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun backDuringEntryKeepsItsFractionAcrossAViewportResize() {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        var viewportHeight by mutableStateOf(844)
        var closes = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                AppTheme { CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f) {
                    CommentsPanel(emptyState(), "0", {}, { closes++ },
                        Modifier.requiredSize(390.dp, viewportHeight.dp).testTag("compact-comments-host"), sheetTopOverride = 100f)
                } }
            }
            compose.mainClock.advanceTimeBy(48)
            fun origin() = compose.onNodeWithTag("compact-comments-host").fetchSemanticsNode().boundsInRoot.top + 100f
            val entryFraction = (panelBounds().top - origin()) / 744f
            assertTrue(entryFraction > 0f && entryFraction < 1f)
            start()
            progress(.4f)
            val heldFraction = entryFraction + (1f - entryFraction) * .4f
            assertEquals(origin() + heldFraction * 744f, panelBounds().top, 1f)
            compose.runOnIdle { viewportHeight = 600 }
            compose.mainClock.advanceTimeByFrame()
            assertEquals("Resizing must preserve the displayed fraction", origin() + heldFraction * 500f, panelBounds().top, 1f)
            progress(.6f)
            assertEquals(origin() + (entryFraction + (1f - entryFraction) * .6f) * 500f, panelBounds().top, 1f)
            cancel()
            compose.mainClock.advanceTimeBy(800)
            assertEquals(origin(), panelBounds().top, 1f)
            assertEquals(0, closes)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun aCommentMenuConsumesTheGestureBeforeItsCompactParent() {
        assumeTrue(readMotionScale(compose.activity.contentResolver) == 1f)
        val thread = CommentThread("comment", CommentAuthor("Author", "", ""), "", "Comment", "0", 0)
        var state by mutableStateOf(CommentsUiState(videoId = "comments-motion",
            content = CommentsContent.Ready(listOf(thread)), overlay = CommentsOverlay.ThreadMenu(thread.id)))
        var closes = 0
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                AppTheme { CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 1f) {
                    CommentsPanel(state, "1", { action ->
                        if (action == CommentAction.CloseMenu) state = state.copy(overlay = CommentsOverlay.None)
                    }, { closes++ }, Modifier.requiredSize(390.dp, 844.dp), sheetTopOverride = 100f)
                } }
            }
            compose.mainClock.advanceTimeBy(240)
            val parentTop = panelBounds().top
            val menuTop = compose.onNodeWithTag("comments-menu").fetchSemanticsNode().boundsInRoot.top
            start()
            progress(.5f)
            assertEquals(parentTop, panelBounds().top, 1f)
            assertTrue(compose.onNodeWithTag("comments-menu").fetchSemanticsNode().boundsInRoot.top > menuTop + 5f)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(200)
            compose.onNodeWithTag("comments-menu").assertDoesNotExist()
            assertEquals(0, closes)
            assertEquals(parentTop, panelBounds().top, 1f)
            start()
            progress(.5f)
            assertTrue(panelBounds().top > parentTop + 5f)
            cancel()
            compose.mainClock.advanceTimeBy(800)
            assertEquals(parentTop, panelBounds().top, 1f)
            assertEquals(0, closes)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun reducedMotionKeepsThePanelStillUntilCommit() {
        var open by mutableStateOf(true)
        var closes = 0
        compose.setContent {
            AppTheme { CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotionScale provides 0f) {
                if (open) CommentsPanel(emptyState(), "0", {}, { closes++; open = false },
                    Modifier.requiredSize(390.dp, 844.dp), sheetTopOverride = 100f)
            } }
        }
        val original = panelBounds()
        start()
        progress(.75f)
        assertEquals(original, panelBounds())
        cancel()
        assertEquals(original, panelBounds())
        assertEquals(0, closes)
        start()
        progress(.75f)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("comments-panel").assertDoesNotExist()
        assertEquals(1, closes)
    }

    private fun emptyState() = CommentsUiState(videoId = "comments-motion", content = CommentsContent.Empty)

    private fun panelBounds(): Rect = compose.onNodeWithTag("comments-panel").fetchSemanticsNode().boundsInRoot

    private fun start() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackStarted(backEvent(0f)) }
        compose.waitForIdle()
    }

    private fun progress(value: Float) {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackProgressed(backEvent(value)) }
        compose.waitForIdle()
    }

    private fun cancel() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        compose.waitForIdle()
    }

    private fun backEvent(progress: Float) = BackEventCompat(0f, 200f, progress, BackEventCompat.EDGE_LEFT)
}
