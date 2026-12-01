package com.hhst.youtubelite.watch

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.watch.data.FixtureWatchRepository
import com.hhst.youtubelite.watch.domain.WatchAction
import com.hhst.youtubelite.watch.domain.WatchContent
import com.hhst.youtubelite.watch.domain.WatchUiState
import com.hhst.youtubelite.watch.presentation.WatchScreen
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WatchRelatedVisibilityAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun phoneHidesRelatedPagingWhileDescriptionAndCommentsRemainUsable() {
        exerciseRelatedVisibility(width = 390, height = 844)
    }

    @Test fun landscapeHidesTheSidebarAndRestoresItWithoutReplacingMetadata() {
        exerciseRelatedVisibility(width = 1000, height = 600)
    }

    private fun exerciseRelatedVisibility(width: Int, height: Int) {
        val page = FixtureWatchRepository.samplePage("bunny").let {
            it.copy(
                video = it.video.copy(description = "Description remains available with recommendations hidden."),
                related = it.related.take(1),
                nextKey = "next-page",
            )
        }
        var state by mutableStateOf(WatchUiState(videoId = page.video.id, content = WatchContent.Ready(page)))
        var showRelated by mutableStateOf(false)
        val actions = CopyOnWriteArrayList<WatchAction>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                    Box(Modifier.requiredSize(width.dp, height.dp)) {
                        WatchScreen(
                            state = state,
                            onAction = { action ->
                                actions += action
                                if (action == WatchAction.ToggleDescription) {
                                    state = state.copy(descriptionExpanded = !state.descriptionExpanded)
                                }
                            },
                            onBack = {},
                            playerSlot = { slot -> Box(slot.background(Color.Black)) },
                            showRelated = showRelated,
                        )
                    }
                }
            }
        }

        val relatedTag = "watch-related-${page.related.single().id}"
        fun assertRelatedAbsent() {
            compose.onNodeWithTag("watch-related").assertDoesNotExist()
            compose.onNodeWithTag(relatedTag).assertDoesNotExist()
            compose.onNodeWithTag("watch-related-loading").assertDoesNotExist()
            compose.onNodeWithTag("watch-related-retry").assertDoesNotExist()
        }
        fun scrollTo(tag: String) {
            compose.onNodeWithTag("watch-scroll").performScrollToNode(hasTestTag(tag))
        }
        fun assertCurrentMetadata() {
            scrollTo("watch-metadata")
            compose.onNodeWithTag("watch-title", useUnmergedTree = true).assertTextEquals(page.video.title)
            compose.onNodeWithTag("watch-description", useUnmergedTree = true).assertExists()
        }

        val player = compose.onNodeWithTag("watch-player-slot").fetchSemanticsNode().boundsInRoot
        assertEquals(width.toFloat(), player.width, 1f)
        assertEquals(player.width * 9f / 16f, player.height, 1f)
        scrollTo("watch-metadata")
        compose.onNodeWithTag("watch-more", useUnmergedTree = true).performClick()
        assertCurrentMetadata()
        scrollTo("watch-comments-card")
        compose.onNodeWithTag("watch-comments-card").performClick()
        assertRelatedAbsent()
        compose.runOnIdle {
            assertTrue(actions.contains(WatchAction.OpenComments(page.video.id)))
            assertEquals(0, actions.count { it == WatchAction.LoadRelated })
            state = state.copy(relatedLoading = true, relatedFailed = true)
        }
        assertRelatedAbsent()

        compose.runOnIdle {
            state = state.copy(relatedLoading = false, relatedFailed = false)
            showRelated = true
        }
        if (width < 931) scrollTo(relatedTag)
        else compose.onNodeWithTag("watch-related").assertExists()
        compose.onNodeWithTag(relatedTag).assertExists()
        compose.waitUntil(5_000) { actions.any { it == WatchAction.LoadRelated } }

        var relatedLoads = 0
        compose.runOnIdle {
            relatedLoads = actions.count { it == WatchAction.LoadRelated }
            showRelated = false
        }
        assertCurrentMetadata()
        scrollTo("watch-comments-card")
        compose.onNodeWithTag("watch-comments-card").performClick()
        assertRelatedAbsent()
        compose.runOnIdle {
            assertEquals(relatedLoads, actions.count { it == WatchAction.LoadRelated })
            assertEquals(2, actions.count { it == WatchAction.OpenComments(page.video.id) })
            showRelated = true
        }

        if (width < 931) scrollTo(relatedTag)
        compose.onNodeWithTag(relatedTag).assertExists()
        assertCurrentMetadata()
    }
}
