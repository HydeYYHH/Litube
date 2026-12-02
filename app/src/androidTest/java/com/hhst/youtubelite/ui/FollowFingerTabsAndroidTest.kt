package com.hhst.youtubelite.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.ui.components.SwipeTabs
import com.hhst.youtubelite.ui.components.SwipeTabContent
import com.hhst.youtubelite.explore.domain.*
import com.hhst.youtubelite.explore.presentation.ExploreScreen
import com.hhst.youtubelite.search.domain.*
import com.hhst.youtubelite.search.presentation.SearchResultsScreen
import com.hhst.youtubelite.subscriptions.domain.*
import com.hhst.youtubelite.subscriptions.presentation.SubscriptionsScreen
import com.hhst.youtubelite.music.presentation.*
import com.hhst.youtubelite.music.domain.MusicCommand
import com.hhst.youtubelite.music.domain.MusicPage
import com.hhst.youtubelite.music.domain.MusicRequest
import com.hhst.youtubelite.R
import com.hhst.youtubelite.home.domain.HomeContent
import com.hhst.youtubelite.home.domain.HomeAction
import com.hhst.youtubelite.home.domain.HomeUiState
import com.hhst.youtubelite.home.presentation.HomeScreen
import com.hhst.youtubelite.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.After
import org.junit.Rule
import org.junit.Test

class FollowFingerTabsAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @After fun disposeContent() {
        compose.runOnUiThread { compose.activity.setContent {} }
    }
    @Test fun homeSwipesKeepThePageAndNavigationStationaryInLtr() = rootSwipe(false)
    @Test fun homeSwipesKeepThePageAndNavigationStationaryInRtl() = rootSwipe(true)

    private fun rootSwipe(rtl: Boolean) {
        val actions = mutableListOf<HomeAction>()
        setContent { AppTheme {
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                HomeScreen(HomeUiState(chips = listOf("All")), actions::add, Modifier.size(360.dp, 600.dp))
            }
        } }
        val viewport = compose.onNodeWithTag("home-screen")
        val navigation = compose.onNodeWithTag("home-navigation")
        val pageBounds = viewport.fetchSemanticsNode().boundsInRoot
        val navigationBounds = navigation.fetchSemanticsNode().boundsInRoot
        actions.clear()
        for (direction in listOf(-1f, 1f)) {
            viewport.performTouchInput {
                down(Offset(width * .5f, height * .5f))
                moveBy(Offset(width * .3f * direction, 0f), 150)
            }
            compose.waitForIdle()
            assertEquals(pageBounds, viewport.fetchSemanticsNode().boundsInRoot)
            assertEquals(navigationBounds, navigation.fetchSemanticsNode().boundsInRoot)
            viewport.performTouchInput { up() }
            compose.waitForIdle()
        }
        assertTrue(actions.none { it is HomeAction.Navigate })
    }

    @Test fun homeCategoriesSwipeOnlyTheFeedWhileLoading() {
        val state = mutableStateOf(HomeUiState(content = HomeContent.Loading, chips = listOf("All", "Music", "Gaming")))
        setContent {
            HomeScreen(state.value, { action ->
                if (action is HomeAction.SelectChip) state.value = state.value.copy(selectedChip = action.chip)
            }, Modifier.size(360.dp, 600.dp))
        }
        swipeContent("home-screen", "home-navigation")
        compose.waitUntil(5_000) { state.value.selectedChip == "Music" }
    }

    @Test fun searchTypesSwipeOnlyTheResultsWhileLoading() {
        val state = mutableStateOf(SearchUiState(query = "music", live = true))
        setContent {
            SearchResultsScreen(state.value, { action ->
                if (action is SearchAction.SelectResultType) state.value = state.value.copy(filters = state.value.filters.copy(type = action.type))
            }, {}, Modifier.size(360.dp, 600.dp))
        }
        swipeContent("search-results", "search-topbar", "search-navigation")
        compose.waitUntil(5_000) { state.value.filters.type == SearchResultType.entries[1] }
    }

    @Test fun exploreCategoriesKeepTheHeaderAndStripStationary() {
        val state = mutableStateOf(ExploreUiState(category = ExploreCategory.entries.first()))
        setContent { AppTheme {
            ExploreScreen(state.value, { action ->
                if (action is ExploreAction.SelectCategory) state.value = state.value.copy(category = action.category)
            }, {}, Modifier.size(360.dp, 600.dp))
        } }
        swipeContent("explore-screen", "explore-topbar", "explore-chips")
        compose.waitUntil(5_000) { state.value.category == ExploreCategory.entries[1] }
    }

    @Test fun subscriptionCategoriesKeepTheHeaderAndNavigationStationary() {
        val state = mutableStateOf(SubscriptionsUiState(signedIn = true))
        setContent { AppTheme {
            SubscriptionsScreen(state.value, { action ->
                if (action is SubscriptionsAction.SelectChip) state.value = state.value.copy(selectedChip = action.chip)
            }, Modifier.size(360.dp, 600.dp))
        } }
        swipeContent("subscriptions-screen", "subscriptions-topbar", "subscriptions-chips", "main-navigation")
        compose.waitUntil(5_000) { state.value.selectedChip == SubscriptionsChip.entries[1] }
    }

    @Test fun musicTabsKeepTheHeaderAndNavigationStationary() {
        val state = mutableStateOf(MusicState(loading = true))
        setContent {
            MusicScreen(
                state = state.value, signedIn = false,
                onTab = { state.value = MusicState(tab = it, loading = true) },
                onNavigate = {}, onBack = {}, onSearch = {}, onSettings = {}, onRefresh = {},
                onFilter = {}, onMore = {}, onOpen = {}, onBrowse = {}, onMenu = {},
                onPlay = { _, _ -> }, onCommand = {}, modifier = Modifier.size(360.dp, 600.dp),
            )
        }
        swipeContent("music-screen", "music-topbar", "music-chips", "music-navigation")
        compose.waitUntil(5_000) { state.value.tab == MusicTab.Library }
    }

    @Test fun musicNavigationKeepsCategoriesAndTracksTheHeldFinger() {
        val categories = listOf(MusicCommand("Relax", "relax"), MusicCommand("Feel good", "feel"))
        val state = mutableStateOf(MusicState(page = MusicPage(filters = categories), navigationFilters = categories))
        setContent {
            MusicScreen(
                state = state.value, signedIn = false,
                onTab = { state.value = MusicState(tab = it, request = MusicRequest(it.browseId), loading = true, navigationFilters = categories) },
                onNavigate = {}, onBack = {}, onSearch = {}, onSettings = {}, onRefresh = {},
                onFilter = {}, onMore = {}, onOpen = {}, onBrowse = {}, onMenu = {},
                onPlay = { _, _ -> }, onCommand = {}, modifier = Modifier.size(360.dp, 600.dp),
            )
        }
        val library = compose.activity.getString(R.string.music_library)
        val chip = compose.onNode(hasText(library) and hasAnyAncestor(hasTestTag("music-chips")))
        val strip = compose.onNodeWithTag("music-chips")
        val headerBounds = compose.onNodeWithTag("music-topbar").fetchSemanticsNode().boundsInRoot
        val categoryBounds = compose.onNodeWithText("Relax").fetchSemanticsNode().boundsInRoot
        fun chipColor(): Color {
            val pixels = strip.captureToImage().toPixelMap()
            val origin = strip.fetchSemanticsNode().boundsInRoot
            val bounds = chip.fetchSemanticsNode().boundsInRoot
            return pixels[(bounds.left - origin.left + 4f).toInt(), (bounds.center.y - origin.top).toInt()]
        }
        val original = chipColor()
        val host = compose.onNodeWithTag("music-screen")
        host.performTouchInput {
            down(Offset(width * .75f, height * .6f))
            moveTo(Offset(width * .5f, height * .6f), 200)
        }
        compose.waitForIdle()
        val held = chipColor()
        assertEquals(MusicTab.Home, state.value.tab)
        assertTrue(kotlin.math.abs(held.red - original.red) > .02f)
        host.performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(original.red, chipColor().red, .02f)
        chip.performClick()
        compose.waitForIdle()
        assertEquals(MusicTab.Library, state.value.tab)
        assertEquals(categoryBounds, compose.onNodeWithText("Relax").fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { state.value = state.value.copy(loading = false, page = MusicPage(title = "Library")) }
        compose.onNodeWithText("Relax").assertIsDisplayed()
        assertEquals(headerBounds, compose.onNodeWithTag("music-topbar").fetchSemanticsNode().boundsInRoot)
        assertEquals(categoryBounds, compose.onNodeWithText("Relax").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.a11y_back)).assertDoesNotExist()
    }

    @Test fun musicCategoriesCanArriveAndChangeAfterThePagerHasBeenLaidOut() {
        val state = mutableStateOf(MusicState(loading = true))
        setContent {
            MusicScreen(
                state = state.value, signedIn = false,
                onTab = { state.value = state.value.copy(tab = it, request = MusicRequest(it.browseId)) },
                onNavigate = {}, onBack = {}, onSearch = {}, onSettings = {}, onRefresh = {},
                onFilter = {}, onMore = {}, onOpen = {}, onBrowse = {}, onMenu = {},
                onPlay = { _, _ -> }, onCommand = {}, modifier = Modifier.size(360.dp, 600.dp),
            )
        }
        compose.waitForIdle()
        for (count in listOf(6, 1, 8, 0, 4)) {
            val filters = List(count) { MusicCommand("Category $it", "category-$it") }
            compose.runOnIdle {
                state.value = state.value.copy(loading = false, filterId = null,
                    page = MusicPage(filters = filters), navigationFilters = filters)
            }
            compose.onNodeWithTag("music-screen").assertIsDisplayed()
            compose.onNodeWithTag("music-chips").assertIsDisplayed()
            filters.lastOrNull()?.let { last ->
                compose.runOnIdle { state.value = state.value.copy(filterId = last.selectionId) }
                compose.waitForIdle()
            }
        }
    }

    @Test fun musicDetailsKeepTheirOwnStateWhileLoadingNavigatingAndReturning() {
        val playlist = MusicRequest("VLplaylist")
        val artist = MusicRequest("UCartist")
        val album = MusicRequest("MPREalbum", "album-params")
        val state = mutableStateOf(MusicState(request = playlist, loading = true))
        setContent {
            MusicScreen(
                state = state.value, signedIn = false, onTab = {},
                onNavigate = {}, onBack = {}, onSearch = {}, onSettings = {}, onRefresh = {},
                onFilter = {}, onMore = {}, onOpen = {}, onBrowse = {}, onMenu = {},
                onPlay = { _, _ -> }, onCommand = {}, modifier = Modifier.size(360.dp, 600.dp),
            )
        }
        compose.waitForIdle()
        val pages = listOf(playlist to "Playlist", artist to "Artist", album to "Album", artist to "Artist", playlist to "Playlist")
        pages.forEachIndexed { depth, (request, title) ->
            compose.runOnIdle { state.value = MusicState(request = request, depth = depth, loading = true) }
            compose.waitForIdle()
            compose.runOnIdle { state.value = state.value.copy(page = MusicPage(title = title), loading = false) }
            compose.onAllNodesWithText(title).onFirst().assertIsDisplayed()
        }
        compose.runOnIdle { state.value = MusicState(request = album, depth = 2, page = MusicPage(title = "Album")) }
        compose.onAllNodesWithText("Album").onFirst().assertIsDisplayed()
        compose.runOnIdle { state.value = MusicState(request = artist, depth = 1, page = MusicPage(title = "Artist")) }
        compose.onAllNodesWithText("Artist").onFirst().assertIsDisplayed()
        compose.runOnIdle { state.value = MusicState(page = MusicPage(title = "Home")) }
        compose.onNodeWithTag("music-chips").assertIsDisplayed()
        compose.runOnIdle { state.value = MusicState(request = playlist, page = MusicPage(title = "Playlist")) }
        compose.onAllNodesWithText("Playlist").onFirst().assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        for ((request, title) in listOf(artist to "Artist", album to "Album", playlist to "Playlist", artist to "Artist")) {
            compose.runOnUiThread { state.value = MusicState(request = request, page = MusicPage(title = title)) }
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("music-screen").assertIsDisplayed()
        }
        compose.mainClock.autoAdvance = true
        compose.onAllNodesWithText("Artist").onFirst().assertIsDisplayed()
    }

    @Test fun returningToATabKeepsItsVisibleContentWhileItReloadsAndClearsItForANewSession() {
        data class Page(val tab: Int, val loading: Boolean = false, val failed: Boolean = false)
        val page = mutableStateOf(Page(0))
        val session = mutableStateOf(0)
        val renderedLoading = mutableListOf<Boolean>()
        setContent {
            Box(Modifier.size(360.dp, 600.dp).testTag("retained-tabs")) {
                SwipeTabContent(listOf(0, 1), page.value.tab, page.value,
                    onSelect = { page.value = Page(it, loading = true) },
                    emptyState = { Page(it, loading = true) }, resetKey = session.value,
                    retainContent = { current, previous -> if (current.loading && !previous.failed) previous else current }) { value, _ ->
                    SideEffect { if (value.tab == 1) renderedLoading += value.loading }
                    Box(Modifier.fillMaxSize().background(when {
                        value.loading -> Color.Yellow
                        value.failed -> Color.Green
                        value.tab == 0 -> Color.Red
                        else -> Color.Blue
                    }))
                }
            }
        }
        compose.runOnIdle { page.value = Page(1) }
        compose.waitForIdle()
        compose.runOnIdle { page.value = Page(0) }
        compose.waitForIdle()
        val host = compose.onNodeWithTag("retained-tabs")
        compose.runOnIdle { renderedLoading.clear() }
        host.performTouchInput { swipeLeft() }
        compose.waitUntil(5_000) { page.value.tab == 1 && page.value.loading }
        fun centerColor(): Color {
            val pixels = host.captureToImage().toPixelMap()
            return pixels[pixels.width / 2, pixels.height / 2]
        }
        assertEquals(Color.Blue, centerColor())
        assertTrue(renderedLoading.isNotEmpty())
        assertTrue(renderedLoading.none { it })
        compose.runOnIdle { page.value = Page(1, failed = true) }
        assertEquals(Color.Green, centerColor())
        compose.runOnIdle { page.value = Page(1, loading = true); session.value++ }
        assertEquals(Color.Yellow, centerColor())
    }

    @Test fun searchTabsRetainTheirOwnResultsAcrossNativeTypeFilterChanges() {
        fun filters(type: SearchResultType) = SearchFilters(type = type,
            selection = SearchSelection(type = if (type == SearchResultType.All) SearchItemKind.ALL else SearchItemKind.VIDEO,
                features = setOf(SearchFeature.HD)))
        fun results(title: String) = SearchContent.Results(SearchPage("cached", listOf(
            SearchResult("abcdefghijk", title, "Channel", "UCchannel", "1 view", "Today", "1:00", ""))))
        val state = mutableStateOf(SearchUiState(query = "cached", filters = filters(SearchResultType.All), content = results("All result")))
        setContent {
            SearchResultsScreen(state.value, { action ->
                if (action is SearchAction.SelectResultType) state.value = state.value.copy(
                    filters = filters(action.type), content = SearchContent.Loading)
            }, {}, Modifier.size(360.dp, 600.dp))
        }
        compose.runOnIdle { state.value = state.value.copy(filters = filters(SearchResultType.Videos), content = results("Video result")) }
        compose.waitForIdle()
        compose.runOnIdle { state.value = state.value.copy(filters = filters(SearchResultType.All), content = results("All result")) }
        compose.waitForIdle()
        swipeContent("search-results", "search-topbar", "search-navigation")
        compose.waitUntil(5_000) { state.value.filters.type == SearchResultType.Videos }
        compose.onNodeWithText("Video result").assertIsDisplayed()
        compose.onNodeWithText("All result").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(query = "different", content = SearchContent.Loading) }
        compose.onNodeWithText("Video result").assertDoesNotExist()
    }

    private fun setContent(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { content() }
        }
    }

    private fun swipeContent(hostTag: String, vararg anchors: String) {
        val nodes = anchors.map { compose.onNodeWithTag(it) }
        val bounds = nodes.map { it.fetchSemanticsNode().boundsInRoot }
        val host = compose.onNodeWithTag(hostTag)
        host.performTouchInput {
            down(Offset(width * .8f, height * .6f))
            moveTo(Offset(width * .15f, height * .6f), 200)
        }
        compose.waitForIdle()
        nodes.forEachIndexed { index, node -> assertEquals(bounds[index], node.fetchSemanticsNode().boundsInRoot) }
        host.performTouchInput { up() }
        compose.waitForIdle()
    }

    @Test fun contentTabsExposeBothPagesWhileHeldAndKeepTheSelectedTabUntilSettled() {
        val selected = mutableStateOf(0)
        setContent { AppTheme {
            Box(Modifier.size(360.dp, 600.dp).testTag("tabs-viewport")) {
                SwipeTabs(listOf(0, 1, 2), selected.value, { selected.value = it }, Modifier.fillMaxSize()) { page, _ ->
                    Box(Modifier.fillMaxSize().background(if (page == 0) Color.Red else Color.Blue).testTag("tab-page-$page"))
                }
            }
        } }
        val host = compose.onNodeWithTag("tabs-viewport")
        val width = host.fetchSemanticsNode().boundsInRoot.width
        var held = false
        try {
            host.performTouchInput { down(Offset(width * .8f, 240f)); advanceEventTime(80); moveTo(Offset(width * .15f, 240f)) }
            held = true
            compose.waitForIdle()
            compose.onNodeWithTag("tab-page-0").assertIsDisplayed()
            compose.onNodeWithTag("tab-page-1").assertIsDisplayed()
            assertEquals(0, selected.value)
            host.performTouchInput { up() }
            held = false
            compose.waitForIdle()
            compose.waitUntil(5_000) { selected.value == 1 }
            assertEquals(1, selected.value)
        } finally { if (held) host.performTouchInput { cancel() } }
    }
}
