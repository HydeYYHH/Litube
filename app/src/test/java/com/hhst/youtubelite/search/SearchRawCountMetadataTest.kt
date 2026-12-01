package com.hhst.youtubelite.search

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.search.data.SearchScenario
import com.hhst.youtubelite.search.domain.SearchAction
import com.hhst.youtubelite.search.domain.SearchContent
import com.hhst.youtubelite.search.domain.SearchFilters
import com.hhst.youtubelite.search.domain.SearchPage
import com.hhst.youtubelite.search.domain.SearchRepository
import com.hhst.youtubelite.search.domain.SearchResult
import com.hhst.youtubelite.search.presentation.SearchResultsViewModel
import com.hhst.youtubelite.watch.domain.toProvisional
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchRawCountMetadataTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }

    @Test fun aNumericPlayerCountCompletesMetadataAndSurvivesCardReentryAndWatchHandoff() = runTest {
        val row = SearchResult("video", "Video", "Author", "UCauthor", "", "Today", "1:00", "cover")
        var metadataReads = 0
        val repository = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters) = SearchPage(query, listOf(row))
            override suspend fun metadata(result: SearchResult): SearchResult {
                metadataReads++
                return result.copy(viewCount = 2_726_356_813L)
            }
        }
        val model = SearchResultsViewModel(repository, SavedStateHandle(), "q", SearchScenario.Results)
        advanceUntilIdle()
        val resolved = (model.uiState.value.content as SearchContent.Results).page.results.single()
        assertEquals("", resolved.views)
        assertEquals(2_726_356_813L, resolved.viewCount)
        assertEquals(resolved.viewCount, resolved.toProvisional().viewCount)
        model.onAction(SearchAction.VisibleResults("q", SearchFilters(), emptyList()))
        model.onAction(SearchAction.VisibleResults("q", SearchFilters(), listOf("video")))
        advanceUntilIdle()
        assertEquals(1, metadataReads)
    }
}
