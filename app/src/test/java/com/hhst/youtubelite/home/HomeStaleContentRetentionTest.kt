package com.hhst.youtubelite.home

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.home.data.FixtureHomeRepository
import com.hhst.youtubelite.home.domain.*
import com.hhst.youtubelite.home.presentation.HomeViewModel
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeStaleContentRetentionTest {
    @Before fun setup() {Dispatchers.setMain(StandardTestDispatcher())}
    @After fun cleanup() {Dispatchers.resetMain()}

    @Test fun returningToAnOldFeedKeepsItsCardsWhileOneQuietRequestIsPending()=runTest {
        var nowMs=1_000_000L;var loads=0
        val gate=CompletableDeferred<HomePage>()
        val initial=FixtureHomeRepository.samplePage()
        val model=HomeViewModel(object:HomeRepository {
            override suspend fun loadHome(filter:String,continuation:String?):HomePage {
                loads++;return if(loads==1)initial else gate.await()
            }
        },SavedStateHandle(),now={nowMs})
        model.onAction(HomeAction.Refresh);advanceUntilIdle()
        val painted=(model.uiState.value.content as HomeContent.Feed).page
        nowMs+=16*60*1000L;model.onForeground();runCurrent()
        try {
            assertTrue("A stale foreground refresh must preserve the displayed feed",model.uiState.value.content is HomeContent.Feed)
            val feed=model.uiState.value.content as HomeContent.Feed
            assertEquals(painted,feed.page);assertTrue(feed.refreshing);assertFalse(feed.userRefresh)
            model.onForeground();runCurrent();assertEquals(2,loads)
        } finally {gate.complete(initial);advanceUntilIdle()}
        assertFalse((model.uiState.value.content as HomeContent.Feed).refreshing)
    }

    @Test fun aFailedQuietRefreshKeepsTheExistingCardsAndLocalRetryState()=runTest {
        var nowMs=1_000_000L;var loads=0
        val gate=CompletableDeferred<HomePage>();val initial=FixtureHomeRepository.samplePage()
        val model=HomeViewModel(object:HomeRepository {
            override suspend fun loadHome(filter:String,continuation:String?):HomePage {
                loads++;return if(loads==1)initial else gate.await()
            }
        },SavedStateHandle(),now={nowMs})
        model.onAction(HomeAction.Refresh);advanceUntilIdle()
        val painted=(model.uiState.value.content as HomeContent.Feed).page
        nowMs+=16*60*1000L;model.onForeground();runCurrent()
        gate.completeExceptionally(IOException("Owned offline fixture"));advanceUntilIdle()
        assertTrue("An automatic refresh failure must retain the existing feed",model.uiState.value.content is HomeContent.Feed)
        val feed=model.uiState.value.content as HomeContent.Feed
        assertEquals(painted,feed.page);assertFalse(feed.refreshing);assertTrue(feed.refreshFailed);assertFalse(feed.userRefresh)
        assertEquals(2,loads)
    }
}
