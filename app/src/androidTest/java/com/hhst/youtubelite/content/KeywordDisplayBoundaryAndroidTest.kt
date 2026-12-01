package com.hhst.youtubelite.content

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.hhst.youtubelite.R
import com.hhst.youtubelite.dearrow.DeArrowService
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.home.data.FixtureHomeRepository
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.home.domain.HomeAction
import com.hhst.youtubelite.home.domain.HomeContent
import com.hhst.youtubelite.home.domain.HomeNavigationRequest
import com.hhst.youtubelite.home.domain.HomeOverlay
import com.hhst.youtubelite.home.domain.HomePage
import com.hhst.youtubelite.home.domain.HomeUiState
import com.hhst.youtubelite.home.presentation.HomeScreen
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.search.domain.SearchAction
import com.hhst.youtubelite.search.domain.SearchChannel
import com.hhst.youtubelite.search.domain.SearchContent
import com.hhst.youtubelite.search.domain.SearchFilters
import com.hhst.youtubelite.search.domain.SearchPage
import com.hhst.youtubelite.search.domain.SearchResult
import com.hhst.youtubelite.search.domain.SearchResultType
import com.hhst.youtubelite.search.domain.SearchUiState
import com.hhst.youtubelite.search.presentation.SearchResultsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class KeywordDisplayBoundaryAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun lateHomeMetadataClosesItsMenuAndRemovesTheWholeCard() = withPolicy {
        val first = FixtureHomeRepository.samplePage().items.filterIsInstance<FeedItem.Video>()[0]
        val survivor = FixtureHomeRepository.samplePage().items.filterIsInstance<FeedItem.Video>()[1]
        var state by mutableStateOf(HomeUiState(content = HomeContent.Feed(HomePage(listOf(first, survivor)))))
        val actions = mutableListOf<HomeAction>()
        compose.runOnUiThread { KeywordFilters.update(KeywordFilterRules(true, listOf(MARKER))) }
        compose.setContent { HomeScreen(state, { action ->
            actions += action
            when (action) {
                is HomeAction.OpenMenu -> state = state.copy(overlay = HomeOverlay.Menu(action.itemId))
                HomeAction.CloseOverlay -> state = state.copy(overlay = HomeOverlay.None)
                else -> Unit
            }
        }) }
        compose.onNodeWithTag("feed-item-${first.id}").assertIsDisplayed()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.a11y_more_actions_for, first.title)).performClick()
        compose.runOnIdle { assertEquals(HomeOverlay.Menu(first.id), state.overlay) }
        compose.runOnIdle {
            state = state.copy(content = HomeContent.Feed(HomePage(listOf(first.copy(metadata = MARKER), survivor))))
        }
        compose.onNodeWithTag("feed-item-${first.id}", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(HomeOverlay.None, state.overlay)
            assertTrue(actions.contains(HomeAction.CloseOverlay))
        }
        compose.onNodeWithText(survivor.title).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(HomeAction.Navigate(HomeNavigationRequest.Watch(survivor.id)), actions.last()) }
    }

    @Test fun everySearchTabRemovesWholeBlockedRowsAndKeepsTheSurvivingDestinationUsable() = withPolicy {
        var state by mutableStateOf(searchState(SearchResultType.All))
        val actions = mutableListOf<SearchAction>()
        compose.setContent { SearchResultsScreen(state, { actions += it }, {}) }
        for (type in SearchResultType.entries) {
            compose.runOnIdle {
                KeywordFilters.update(KeywordFilterRules())
                state = searchState(type)
            }
            compose.onNodeWithTag(rowTag(type, BLOCKED_ID)).assertIsDisplayed()
            compose.runOnIdle { KeywordFilters.update(KeywordFilterRules(true, listOf(MARKER))) }
            compose.onNodeWithTag(rowTag(type, BLOCKED_ID), useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag(rowTag(type, KEEP_ID)).assertIsDisplayed()
            compose.onNodeWithText(KEEP_TITLE).performClick()
            compose.runOnIdle {
                val expected = when (type) {
                    SearchResultType.Channels -> SearchAction.OpenChannel(KEEP_ID)
                    SearchResultType.Playlists -> SearchAction.OpenPlaylist(KEEP_ID)
                    SearchResultType.Songs, SearchResultType.Albums, SearchResultType.Artists,
                    SearchResultType.Podcasts, SearchResultType.Episodes -> SearchAction.OpenMusic(
                        (state.content as SearchContent.Results).page.music.first { it.key == KEEP_ID })
                    else -> SearchAction.OpenResult(KEEP_ID)
                }
                assertEquals(type.name, expected, actions.last())
            }
        }
    }

    @Test fun fullyFilteredPagesKeepManualContinuationInHomeAndEverySearchTab() = withPolicy {
        var screen by mutableIntStateOf(-1)
        val homeActions = mutableListOf<HomeAction>()
        val searchActions = mutableListOf<SearchAction>()
        val blocked = FixtureHomeRepository.samplePage().items.filterIsInstance<FeedItem.Video>().first().copy(title = MARKER)
        compose.runOnUiThread { KeywordFilters.update(KeywordFilterRules(true, listOf(MARKER))) }
        compose.setContent {
            if (screen < 0) HomeScreen(HomeUiState(content = HomeContent.Feed(
                HomePage(listOf(blocked), nextKey = "home-next"), emptyAutoLoads = 3)), { homeActions += it })
            else {
                val state = searchState(SearchResultType.entries[screen], survivors = false)
                val content = state.content as SearchContent.Results
                SearchResultsScreen(state.copy(content = content.copy(
                    page = content.page.copy(nextCursor = "search-next"), emptyAutoLoads = 3)), { searchActions += it }, {})
            }
        }
        compose.onNodeWithTag("feed-item-${blocked.id}", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.load_more)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(HomeAction.LoadNext), homeActions) }
        for (type in SearchResultType.entries) {
            compose.runOnIdle { screen = type.ordinal; searchActions.clear() }
            compose.onNodeWithTag(rowTag(type, BLOCKED_ID), useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText(compose.activity.getString(R.string.load_more)).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(type.name, listOf(SearchAction.LoadMore), searchActions) }
        }
    }

    @Test fun lateDeArrowTitlesRemoveWholeVideoAndShortCardsWithoutFallingBackToOriginalTitles() = withPolicy { prefs ->
        val service = GlobalContext.get().get<DeArrowService>()
        val video = FixtureHomeRepository.samplePage().items.filterIsInstance<FeedItem.Video>().first()
        val originalTitle = "Original allowed display title"
        val ids = listOf("kwHomeVideo", "kwHomeShort", "kwSearchVid", "kwSearchSht")
        ids.forEach { service.store(DeArrowService.Branding(it, MARKER, null), 60_000) }
        var screen by mutableIntStateOf(0)
        compose.runOnUiThread { KeywordFilters.update(KeywordFilterRules(true, listOf(MARKER))) }
        compose.setContent {
            val id = ids[screen]
            if (screen < 2) {
                val item = video.copy(id = id, title = originalTitle)
                HomeScreen(HomeUiState(content = HomeContent.Feed(HomePage(listOf(
                    if (screen == 0) item else FeedItem.Shorts("test-shorts", listOf(item)))))), {})
            } else {
                val result = searchVideo(id, originalTitle)
                SearchResultsScreen(SearchUiState(query = "test", content = SearchContent.Results(
                    SearchPage("test", if (screen == 2) listOf(result) else emptyList(),
                        shorts = if (screen == 3) listOf(result) else emptyList())),
                    filters = SearchFilters(type = if (screen == 3) SearchResultType.Shorts else SearchResultType.All)), {}, {})
            }
        }
        for (index in ids.indices) {
            compose.runOnIdle { prefs.setEnabled(PreferenceKeys.DEARROW_TITLES, false); screen = index }
            val tag = when (index) {
                0 -> "feed-item-${ids[index]}"
                1 -> "short-${ids[index]}"
                2 -> "search-result-${ids[index]}"
                else -> "search-short-result-${ids[index]}"
            }
            compose.onNodeWithTag(tag).assertIsDisplayed()
            compose.runOnIdle { prefs.setEnabled(PreferenceKeys.DEARROW_TITLES, true) }
            compose.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText(originalTitle, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText(MARKER, useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle { prefs.setEnabled(PreferenceKeys.DEARROW_TITLES, false) }
            compose.onNodeWithTag(tag).assertIsDisplayed()
        }
        ids.forEach { service.store(DeArrowService.Branding(it, null, null), 0) }
    }

    private fun searchState(type: SearchResultType, survivors: Boolean = true): SearchUiState {
        val rows = listOf(searchVideo(BLOCKED_ID, MARKER)) + if (survivors) listOf(searchVideo(KEEP_ID, KEEP_TITLE)) else emptyList()
        return SearchUiState(query = "test", filters = SearchFilters(type = type), content = SearchContent.Results(
            SearchPage("test", results = if (type in listOf(SearchResultType.All, SearchResultType.Videos)) rows else emptyList(),
                shorts = if (type == SearchResultType.Shorts) rows else emptyList(),
                channels = if (type == SearchResultType.Channels) rows.map { SearchChannel(it.id, it.title, "", "", "bunny") } else emptyList(),
                playlists = if (type == SearchResultType.Playlists) rows.map {
                    PlaylistSummary(it.id, it.title, "Creator", "creator", 2, "bunny", "", null)
                } else emptyList(), music = if (type in listOf(SearchResultType.Songs, SearchResultType.Albums,
                    SearchResultType.Artists, SearchResultType.Podcasts, SearchResultType.Episodes)) rows.map {
                    MusicEntry(MusicKind.SONG, it.title, videoId = it.id)
                } else emptyList())))
    }

    private fun rowTag(type: SearchResultType, id: String) = when (type) {
        SearchResultType.All, SearchResultType.Videos -> "search-result-$id"
        SearchResultType.Shorts -> "search-short-result-$id"
        SearchResultType.Channels -> "search-channel-result-$id"
        SearchResultType.Playlists -> "playlist-search-$id"
        SearchResultType.Songs, SearchResultType.Albums, SearchResultType.Artists,
        SearchResultType.Podcasts, SearchResultType.Episodes -> "music-search-$id"
    }

    private fun searchVideo(id: String, title: String) = SearchResult(id, title, "Creator", "creator", "", "", "2:00", "bunny")

    private fun withPolicy(block: (ExtensionManager) -> Unit) {
        val prefs = GlobalContext.get().get<ExtensionManager>()
        val originalRules = KeywordFilters.state.value.rules
        val keys = listOf(PreferenceKeys.DEARROW_TITLES, PreferenceKeys.DEARROW_THUMBNAILS)
        val originalPrefs = keys.associateWith(prefs::isEnabled)
        try {
            compose.runOnUiThread {
                prefs.importPreferences(keys.associateWith { false }, null)
                KeywordFilters.update(KeywordFilterRules())
            }
            block(prefs)
        } finally {
            compose.runOnUiThread {
                prefs.importPreferences(originalPrefs, null)
                KeywordFilters.update(originalRules)
            }
        }
    }

    companion object {
        private const val MARKER = "Restricted keyword marker"
        private const val BLOCKED_ID = "blocked"
        private const val KEEP_ID = "survivor"
        private const val KEEP_TITLE = "Allowed survivor"
    }
}
