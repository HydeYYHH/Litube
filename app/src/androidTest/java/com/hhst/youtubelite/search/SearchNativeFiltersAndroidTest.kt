package com.hhst.youtubelite.search

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.hhst.youtubelite.search.domain.*
import com.hhst.youtubelite.search.presentation.SearchResultsScreen
import com.hhst.youtubelite.ui.design.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import androidx.test.espresso.Espresso

class SearchNativeFiltersAndroidTest {
    @get:Rule val compose = createComposeRule()
    private fun group(dimension: SearchDimension, name: String, selected: String, next: String, nextSelected: Boolean = false) =
        SearchFilterGroup(name, listOf(SearchFilterOption(null, selected, !nextSelected, nextSelected),
            SearchFilterOption("issued-${dimension.name}", next, nextSelected, !nextSelected)), dimension)
    private fun state(active: Boolean = false) = SearchUiState(query = "rose", content = SearchContent.Empty("rose"), live = true, filtersOpen = true,
        filterGroups = listOf(group(SearchDimension.TYPE, "Type", "All", "Videos", active),
            group(SearchDimension.UPLOAD_DATE, "Upload date", "Any time", "This year"),
            group(SearchDimension.DURATION, "Duration", "Any", "Under 3 minutes"),
            group(SearchDimension.FEATURES, "Features", "None", "HD"),
            group(SearchDimension.ORDER, "Sort by", "Relevance", "Popular")))

    @Test fun everyServerGroupRemainsReachableAndEmitsOnlyItsIssuedCapability() {
        val actions = mutableListOf<SearchAction>()
        val current = mutableStateOf(state(active = false))
        compose.setContent { AppTheme { SearchResultsScreen(current.value, actions::add, {}) } }
        compose.onNodeWithTag("search-filter-reset").assertDoesNotExist()
        for ((dimension, tag, label) in listOf(
            Triple(SearchDimension.UPLOAD_DATE, "date", "This year"),
            Triple(SearchDimension.DURATION, "duration", "Under 3 minutes"), Triple(SearchDimension.FEATURES, "features", "HD"),
            Triple(SearchDimension.ORDER, "order", "Popular"))) {
            compose.onNodeWithTag("search-filter-$tag").performScrollTo().assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label).assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(SearchAction.SelectFilter("issued-${dimension.name}"), actions.last())
            if (dimension == SearchDimension.FEATURES) {
                compose.onNodeWithTag("search-filter-features-sheet").assertIsDisplayed()
                Espresso.pressBack()
            }
        }
        compose.runOnIdle {
            current.value = state().copy(filterGroups = listOf(group(SearchDimension.UPLOAD_DATE, "Upload date", "Any time", "This year", true)))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("search-filter-reset").performScrollTo().performClick()
        assertEquals(SearchAction.ResetFilters, actions.last())
    }

    @Test fun loadingDisablesOldCapabilitiesAndRestoredContentReenablesThem() {
        val current = mutableStateOf(state())
        compose.setContent { AppTheme { SearchResultsScreen(current.value, {}, {}) } }
        compose.onNodeWithTag("search-filter-date").assertIsEnabled()
        compose.runOnIdle { current.value = current.value.copy(content = SearchContent.Loading) }
        compose.onNodeWithTag("search-filter-date").assertIsNotEnabled()
        compose.runOnIdle { current.value = current.value.copy(content = SearchContent.Empty("rose")) }
        compose.onNodeWithTag("search-filter-date").assertIsEnabled()
    }

    @Test fun featuresExposeEachCheckedOptionAndAllowRemovingASelectedOne() {
        val actions = mutableListOf<SearchAction>()
        val groups = listOf(SearchFilterGroup("Features", listOf(
            SearchFilterOption(null, "HD", true, false, feature = SearchFeature.HD),
            SearchFilterOption("captions", "Subtitles", true, true),
            SearchFilterOption("live", "Live", false, true),
        ), SearchDimension.FEATURES))
        compose.setContent {
            AppTheme { SearchResultsScreen(state().copy(filterGroups = groups), actions::add, {}) }
        }
        compose.onNodeWithTag("search-filter-features").performClick()
        compose.onNodeWithText("HD").assertIsOn().performClick()
        compose.onNodeWithText("Subtitles").assertIsOn().performClick()
        compose.onNodeWithText("Live").assertIsOff()
        compose.runOnIdle {
            assertEquals(listOf(SearchAction.RemoveFeature(SearchFeature.HD), SearchAction.SelectFilter("captions")), actions)
        }
    }
}
