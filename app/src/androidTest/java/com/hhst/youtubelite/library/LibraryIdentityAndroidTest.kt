package com.hhst.youtubelite.library

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import com.hhst.youtubelite.R
import com.hhst.youtubelite.library.data.FixtureLibraryRepository
import com.hhst.youtubelite.library.domain.*
import com.hhst.youtubelite.library.presentation.YouScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibraryIdentityAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun page() = YouPage(AccountProfile("Litube Studio", "@litube", "sintel", "litube"),
        FixtureLibraryRepository.historyEntries(),
        FixtureLibraryRepository.collections())

    @Test fun signedInLibraryShowsTheLikedRowAndNoSourceSwitch() {
        val actions = mutableListOf<LibraryAction>()
        var inboxOpens = 0
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                YouScreen(LibraryUiState(signedIn = true, content = LibraryContent.Ready(page())), actions::add,
                    notificationCount = 120, onNotifications = { inboxOpens++ })
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("you-library").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("you-source").assertCountEquals(0)
        compose.onNodeWithTag("library-row-LikedVideos").assertExists()
        compose.onNodeWithTag("library-row-WatchLater").assertExists()
        val bell = compose.onNodeWithTag("you-notifications").assertIsDisplayed()
            .assertContentDescriptionEquals("${compose.activity.getString(R.string.settings_notifications)}: 120")
        val search = compose.onNodeWithContentDescription(compose.activity.getString(R.string.a11y_search_youtube))
            .assertIsDisplayed()
        assertTrue("The inbox must precede Search without overlapping its touch target",
            bell.fetchSemanticsNode().boundsInRoot.right <= search.fetchSemanticsNode().boundsInRoot.left)
        compose.onNodeWithTag("you-notifications-count", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("99+").assertIsDisplayed()
        bell.performClick()
        compose.runOnIdle {
            assertEquals(1, inboxOpens)
            assertTrue(actions.isEmpty())
        }
        search.performClick()
        compose.runOnIdle {
            assertEquals(1, inboxOpens)
            assertEquals(listOf(LibraryAction.OpenSearch), actions)
        }
    }

    @Test fun theLibraryPageNeverRendersASourceSwitch() {
        compose.setContent {
            YouScreen(LibraryUiState(signedIn = false, content = LibraryContent.Ready(page())), {})
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("you-library").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("you-source").assertCountEquals(0)
        compose.onAllNodesWithTag("library-row-LikedVideos").assertCountEquals(0)
        compose.onNodeWithTag("library-row-WatchLater").assertExists()
    }
}
