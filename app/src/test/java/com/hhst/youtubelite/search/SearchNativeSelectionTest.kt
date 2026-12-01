package com.hhst.youtubelite.search

import java.io.IOException

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.search.domain.*
import com.hhst.youtubelite.search.presentation.SearchResultsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchNativeSelectionTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }
    private val selection = SearchSelection(SearchItemKind.VIDEO, SearchUploadDate.ThisYear,
        SearchDuration.UNDER_THREE_MINUTES, setOf(SearchFeature.HD), SearchOrder.POPULARITY)
    private fun page(query: String, option: String, applied: SearchFilters = SearchFilters()) =
        SearchPage(query, listOf(SearchResult("aaaaaaaaaaa", query, "Author", "UCauthor", "Views", "Today", "3:00", "image")),
            filterGroups = listOf(SearchFilterGroup("Type", listOf(SearchFilterOption(option, "Videos", false, true,
                SearchItemKind.VIDEO, selection)), SearchDimension.TYPE)), appliedFilters = applied)

    @Test fun selectedProtocolStateSurvivesRecreationWithoutPersistingCapabilities() = runTest {
        val requests = mutableListOf<SearchFilters>()
        val repo = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters): SearchPage {
                requests += filters
                return page(query, "current", filters)
            }
            override suspend fun selectFilter(query: String, optionId: String) = page(query, "renewed", SearchFilters(selection = selection))
        }
        val saved = SavedStateHandle()
        val first = SearchResultsViewModel(repo, saved, "rose")
        advanceUntilIdle()
        first.onAction(SearchAction.SelectFilter("current"))
        advanceUntilIdle()
        assertEquals(selection, first.uiState.value.filters.selection)
        assertEquals("renewed", first.uiState.value.filterGroups.single().options.single().id)
        val recreated = SearchResultsViewModel(repo, saved, "ignored")
        advanceUntilIdle()
        assertEquals(selection, requests.last().selection)
        assertEquals("rose", recreated.uiState.value.query)
        assertEquals(selection, recreated.uiState.value.filters.selection)
        assertFalse(saved.keys().any { key -> saved.get<Any?>(key)?.toString()?.contains("renewed") == true })
    }

    @Test fun aSecondChoiceDuringLoadingIsIgnoredAndALateOldChoiceCannotReplaceTheNextQuery() = runTest {
        val delayed = CompletableDeferred<SearchPage>()
        val choices = mutableListOf<String>()
        val repo = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters) = page(query, "choice-$query")
            override suspend fun selectFilter(query: String, optionId: String): SearchPage {
                choices += optionId
                return withContext(NonCancellable) { delayed.await() }
            }
        }
        val vm = SearchResultsViewModel(repo, SavedStateHandle(), "rose")
        advanceUntilIdle()
        vm.onAction(SearchAction.SelectFilter("choice-rose"))
        runCurrent()
        vm.onAction(SearchAction.SelectFilter("choice-rose"))
        runCurrent()
        assertEquals(listOf("choice-rose"), choices)
        vm.onAction(SearchAction.SubmitSearch("second"))
        runCurrent()
        assertEquals("second", vm.uiState.value.query)
        delayed.complete(page("rose", "obsolete", SearchFilters(selection = selection)))
        advanceUntilIdle()
        val state = vm.uiState.value
        assertEquals("second", (state.content as SearchContent.Results).page.query)
        assertEquals(SearchFilters(), state.filters)
        assertEquals("choice-second", state.filterGroups.single().options.single().id)
    }

    @Test fun cancelledSelectionRestoresRetryableContentAndResetClearsAppliedState() = runTest {
        var canceled = true
        val repo = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters) = page(query, "choice", filters)
            override suspend fun selectFilter(query: String, optionId: String): SearchPage {
                if (canceled) throw CancellationException("cancelled")
                return page(query, "renewed", SearchFilters(selection = selection))
            }
        }
        val vm = SearchResultsViewModel(repo, SavedStateHandle(), "rose")
        advanceUntilIdle()
        vm.onAction(SearchAction.SelectFilter("choice"))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.content is SearchContent.Results)
        assertEquals("choice", vm.uiState.value.filterGroups.single().options.single().id)
        canceled = false
        vm.onAction(SearchAction.SelectFilter("choice"))
        advanceUntilIdle()
        assertEquals(selection, vm.uiState.value.filters.selection)
        vm.onAction(SearchAction.ResetFilters)
        advanceUntilIdle()
        assertEquals(SearchFilters(), vm.uiState.value.filters)
        assertTrue(vm.uiState.value.content is SearchContent.Results)
    }

    @Test fun removingOneFeatureKeepsTheOtherFeaturesAndPaintedResultsDuringTheRead() = runTest {
        val both = selection.copy(features = setOf(SearchFeature.HD, SearchFeature.HDR))
        val retained = CompletableDeferred<Unit>()
        val updated = mutableListOf<SearchFilters>()
        val repo = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters): SearchPage {
                updated += filters
                if (updated.size == 1) return page(query, "choice", filters.copy(selection = both))
                retained.await()
                return page(query, "choice", filters)
            }
        }
        val vm = SearchResultsViewModel(repo, SavedStateHandle(), "rose")
        runCurrent()
        val current = vm.uiState.value.content
        vm.onAction(SearchAction.RemoveFeature(SearchFeature.HD))
        runCurrent()
        assertTrue(vm.uiState.value.refreshing)
        assertEquals(current, vm.uiState.value.content)
        assertEquals(both.copy(features = setOf(SearchFeature.HDR)), updated.last().selection)
        retained.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.refreshing)
        assertEquals(setOf(SearchFeature.HDR), vm.uiState.value.filters.selection?.features)
    }

    @Test fun resetRetiresAPendingSelectionEvenWhenTheRepositoryReturnsAfterCancellation() = runTest {
        val delayed = CompletableDeferred<SearchPage>()
        val repo = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters) = page(query, "choice", filters)
            override suspend fun selectFilter(query: String, optionId: String) = withContext(NonCancellable) { delayed.await() }
        }
        val vm = SearchResultsViewModel(repo, SavedStateHandle(), "rose")
        advanceUntilIdle()
        vm.onAction(SearchAction.SelectFilter("choice"))
        runCurrent()
        vm.onAction(SearchAction.ResetFilters)
        runCurrent()
        delayed.complete(page("rose", "obsolete", SearchFilters(selection = selection)))
        advanceUntilIdle()
        assertEquals(SearchFilters(), vm.uiState.value.filters)
        assertEquals("choice", vm.uiState.value.filterGroups.single().options.single().id)
        assertTrue(vm.uiState.value.content is SearchContent.Results)
    }

    @Test fun failedRefreshDuringAppendRestoresAnIdleCursorAndRejectsTheLateAppend() = runTest {
        val delayed = CompletableDeferred<SearchPage>()
        var searches = 0
        var appends = 0
        val repo = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters): SearchPage {
                if (++searches > 1) throw IOException("fixture")
                return page(query, "choice").copy(nextCursor = "next")
            }
            override suspend fun next(query: String, filters: SearchFilters, cursor: String): SearchPage {
                if (++appends == 1) return withContext(NonCancellable) { delayed.await() }
                return page(query, "choice").copy(results = page(query, "choice").results.map { it.copy(id = "fresh-tail") })
            }
        }
        val vm = SearchResultsViewModel(repo, SavedStateHandle(), "rose")
        runCurrent()
        vm.onAction(SearchAction.LoadMore)
        runCurrent()
        assertTrue((vm.uiState.value.content as SearchContent.Results).loadingMore)
        vm.onAction(SearchAction.Retry)
        runCurrent()
        val restored = vm.uiState.value.content as SearchContent.Results
        assertFalse(restored.loadingMore)
        assertTrue(restored.loadMoreFailed)
        assertEquals("next", restored.page.nextCursor)
        vm.onAction(SearchAction.LoadMore)
        runCurrent()
        delayed.complete(page("rose", "obsolete").copy(results = page("rose", "obsolete").results.map { it.copy(id = "old-tail") }))
        advanceUntilIdle()
        assertEquals(2, appends)
        assertEquals(listOf("aaaaaaaaaaa", "fresh-tail"), (vm.uiState.value.content as SearchContent.Results).page.results.map { it.id })
        assertFalse((vm.uiState.value.content as SearchContent.Results).loadingMore)
    }
}
