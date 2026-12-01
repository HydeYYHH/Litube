package com.hhst.youtubelite.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import com.hhst.youtubelite.playlist.data.FixturePlaylistRepository
import com.hhst.youtubelite.search.data.FixtureSearchRepository
import com.hhst.youtubelite.search.domain.SearchAction
import com.hhst.youtubelite.search.domain.SearchContent
import com.hhst.youtubelite.search.domain.SearchPage
import com.hhst.youtubelite.search.domain.SearchUiState
import com.hhst.youtubelite.search.presentation.SearchResultsScreen
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MixedSearchResultsAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun allResultsDisplayAndOpenEachNonVideoKindWithoutATypeFilter() {
        val channel = FixtureSearchRepository.sampleChannels().first()
        val playlist = FixturePlaylistRepository.summaries().first()
        val short = FixtureSearchRepository.sampleShorts().first()
        var page by mutableStateOf(SearchPage("query", emptyList(), channels = listOf(channel)))
        val actions = mutableListOf<SearchAction>()
        compose.setContent {
            SearchResultsScreen(SearchUiState(query = "query", content = SearchContent.Results(page)), actions::add, {})
        }
        compose.onNodeWithTag("search-channel-result-${channel.id}").assertIsDisplayed()
        compose.onNodeWithTag("search-channel-name-${channel.id}", useUnmergedTree = true).onParent().performClick()
        compose.runOnIdle { assertTrue(SearchAction.OpenChannel(channel.id) in actions) }

        compose.runOnIdle { page = SearchPage("query", emptyList(), playlists = listOf(playlist)) }
        compose.onNodeWithTag("playlist-search-${playlist.id}").assertIsDisplayed()
        compose.onNodeWithTag("playlist-cover-${playlist.id}").performClick()
        compose.runOnIdle { assertTrue(SearchAction.OpenPlaylist(playlist.id) in actions) }

        compose.runOnIdle { page = SearchPage("query", emptyList(), shorts = listOf(short)) }
        compose.onNodeWithTag("search-short-result-${short.id}").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(SearchAction.OpenResult(short.id) in actions)
            assertTrue(actions.filterIsInstance<SearchAction.VisibleResults>().any { short.id in it.videoIds })
        }
    }

    @Test fun mixedKindsWithTheSameIdRemainDistinctAndReachTheirSharedPageFooter() {
        val video = FixtureSearchRepository.sampleResults().first().copy(id = "shared")
        val channel = FixtureSearchRepository.sampleChannels().first().copy(id = "shared")
        val playlist = FixturePlaylistRepository.summaries().first().copy(id = "shared")
        val short = FixtureSearchRepository.sampleShorts().first().copy(id = "shared")
        val page = SearchPage("query", listOf(video), listOf(playlist), listOf(channel), listOf(short), "next")
        val actions = mutableListOf<SearchAction>()
        compose.setContent {
            SearchResultsScreen(SearchUiState(query = "query", content = SearchContent.Results(page)), actions::add, {})
        }
        compose.onNodeWithTag("search-result-shared").assertIsDisplayed()
        compose.onNodeWithTag("search-results-list").performScrollToNode(hasTestTag("search-channel-result-shared"))
        compose.onNodeWithTag("search-channel-result-shared").assertIsDisplayed()
        compose.onNodeWithTag("search-results-list").performScrollToNode(hasTestTag("playlist-search-shared"))
        compose.onNodeWithTag("playlist-search-shared").assertIsDisplayed()
        compose.onNodeWithTag("search-results-list").performScrollToNode(hasTestTag("search-shorts-shelf"))
        compose.onNodeWithTag("search-short-result-shared").assertIsDisplayed()
        compose.onNodeWithTag("search-results-list").performScrollToNode(hasTestTag("paging-footer"))
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(SearchAction.AutomaticLoadMore in actions) }
    }
}
