package com.hhst.youtubelite.home

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.home.domain.HomeAction
import com.hhst.youtubelite.home.domain.HomeCatalog
import com.hhst.youtubelite.home.domain.HomeContent
import com.hhst.youtubelite.home.domain.HomePage
import com.hhst.youtubelite.home.domain.HomeRepository
import com.hhst.youtubelite.home.presentation.HomeViewModel
import java.io.IOException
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
class HomeFilterRestorationTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }

    private class FiltersRepository(override val filters: List<String>, var failures: Int = 0,
        private val catalog: HomeCatalog? = null) : HomeRepository {
        val reads = mutableListOf<String>()
        override suspend fun loadHome(filter: String, continuation: String?): HomePage {
            reads += filter
            check(filter in filters) { "filter_unavailable" }
            if (failures > 0) {
                failures--
                throw IOException("offline")
            }
            return HomePage(emptyList(), catalog = catalog)
        }
    }

    @Test fun legacyChartsSelectionLoadsAndRefreshesTheCurrentMusicRoute() = runTest {
        val saved = SavedStateHandle(mapOf("catalog" to true, "chip" to "Music charts"))
        val repository = FiltersRepository(listOf("All", "Music", "Gaming", "Live", "News", "Sports"))
        val vm = HomeViewModel(repository, saved, loadOnStart = true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.content is HomeContent.Empty)
        assertEquals("Music", vm.uiState.value.selectedChip)
        assertEquals(repository.filters, vm.uiState.value.chips)
        assertEquals("Music", saved.get<String>("chip"))
        assertEquals(false, saved.get<Boolean>("catalog"))
        vm.onAction(HomeAction.Refresh)
        advanceUntilIdle()
        assertEquals(listOf("Music", "Music"), repository.reads)
        assertTrue(vm.uiState.value.content is HomeContent.Empty)
    }

    @Test fun aFailedMigratedMusicReadRetriesTheSameSupportedRoute() = runTest {
        val repository = FiltersRepository(listOf("All", "Music"), failures = 1)
        val vm = HomeViewModel(repository, SavedStateHandle(mapOf("catalog" to true, "chip" to "Music charts")),
            loadOnStart = true)
        advanceUntilIdle()
        assertEquals(HomeContent.Failed, vm.uiState.value.content)
        vm.onAction(HomeAction.Refresh)
        advanceUntilIdle()
        assertEquals(listOf("Music", "Music"), repository.reads)
        assertTrue(vm.uiState.value.content is HomeContent.Empty)
    }

    @Test fun unknownLegacySelectionsUseAnAdvertisedDefaultAndClearTheOldMode() = runTest {
        for (filters in listOf(listOf("All", "Music"), listOf("Music", "Sports"))) {
            val saved = SavedStateHandle(mapOf("catalog" to true, "chip" to "Retired category"))
            val repository = FiltersRepository(filters)
            val vm = HomeViewModel(repository, saved, loadOnStart = true)
            advanceUntilIdle()
            assertEquals(listOf(filters.first()), repository.reads)
            assertEquals(filters.first(), saved.get<String>("chip"))
            assertEquals(false, saved.get<Boolean>("catalog"))
            assertEquals(filters, vm.uiState.value.chips)
            assertTrue(vm.uiState.value.content is HomeContent.Empty)
        }
    }

    @Test fun nativeSelectionsStayAuthoritativeAcrossCatalogMetadataRefreshAndReconstruction() = runTest {
        val saved = SavedStateHandle(mapOf("catalog" to true, "chip" to "Live"))
        val repository = FiltersRepository(listOf("All", "Music", "Live"), catalog = HomeCatalog.Popular)
        val vm = HomeViewModel(repository, saved, loadOnStart = true)
        advanceUntilIdle()
        assertEquals("Live", vm.uiState.value.selectedChip)
        assertEquals(repository.filters, vm.uiState.value.chips)
        vm.onAction(HomeAction.SelectChip("Music"))
        advanceUntilIdle()
        vm.onAction(HomeAction.Refresh)
        advanceUntilIdle()
        assertEquals(listOf("Live", "Music", "Music"), repository.reads)
        assertEquals("Music", vm.uiState.value.selectedChip)
        assertEquals(repository.filters, vm.uiState.value.chips)
        val restored = HomeViewModel(repository, saved, loadOnStart = true)
        advanceUntilIdle()
        assertEquals("Music", restored.uiState.value.selectedChip)
        assertEquals(repository.filters, restored.uiState.value.chips)
        assertEquals(listOf("Live", "Music", "Music", "Music"), repository.reads)
    }
}
