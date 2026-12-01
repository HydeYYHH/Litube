package com.hhst.youtubelite.home

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.home.domain.FeedMenuAction
import com.hhst.youtubelite.home.domain.HomeAction
import com.hhst.youtubelite.home.domain.HomeContent
import com.hhst.youtubelite.home.domain.HomeNavigationRequest
import com.hhst.youtubelite.home.domain.HomeOverlay
import com.hhst.youtubelite.home.domain.HomePage
import com.hhst.youtubelite.home.domain.HomeRepository
import com.hhst.youtubelite.home.domain.HomeUiState
import com.hhst.youtubelite.home.presentation.HomeViewModel
import com.hhst.youtubelite.saves.domain.SaveChoice
import com.hhst.youtubelite.saves.domain.SaveRepository
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
class HomeSessionIsolationTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }

    private data class Read(val account: String, val filter: String, val continuation: String?,
        val response: CompletableDeferred<HomePage> = CompletableDeferred())

    private class Home : HomeRepository {
        var account = "a"
        override val filters = listOf("All", "Music")
        val reads = mutableListOf<Read>()
        override suspend fun loadHome(filter: String, continuation: String?): HomePage {
            val read = Read(account, filter, continuation)
            reads += read
            // Delayed transport completion must not revive an obsolete account even after cancellation.
            return withContext(NonCancellable) { read.response.await() }
        }
    }

    private fun page(id: String, next: String? = null, generation: Long = 1) = HomePage(listOf(
        FeedItem.Video(id, id, "author", "", "", "1:00", "channel-$id", feedbackGeneration = generation),
    ), nextKey = next)

    @Test fun changingAccountClearsVisibleRowsCursorsAndMenuBeforeTheNewReadCanFail() = runTest {
        val home = Home()
        val vm = HomeViewModel(home, SavedStateHandle(), loadOnStart = true)
        vm.updateSession(true, 1, "avatar-a")
        runCurrent()
        home.reads.single().response.complete(page("a-video", "a-next"))
        runCurrent()
        vm.onAction(HomeAction.OpenMenu("a-video"))
        vm.onAction(HomeAction.MenuSelected(FeedMenuAction.Share))
        vm.onAction(HomeAction.OpenMenu("a-video"))
        val states = mutableListOf<HomeUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.toList(states) }

        home.account = "b"
        vm.updateSession(true, 2, "avatar-b")
        assertEquals(HomeContent.Loading, vm.uiState.value.content)
        assertEquals(HomeOverlay.None, vm.uiState.value.overlay)
        assertEquals("avatar-b", vm.uiState.value.avatar)
        vm.onAction(HomeAction.LoadNext)
        vm.onAction(HomeAction.AutomaticLoadNext)
        runCurrent()
        assertEquals(listOf("a", "b"), home.reads.map { it.account })
        assertTrue(home.reads.all { it.continuation == null })
        home.reads.last().response.completeExceptionally(IOException("offline"))
        runCurrent()
        assertEquals(HomeContent.Failed, vm.uiState.value.content)
        assertTrue(states.filter { it.sessionGeneration == 2L }.none { it.content is HomeContent.Feed })
        val navigation = mutableListOf<HomeNavigationRequest>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.navigationRequests.toList(navigation) }
        assertTrue(navigation.isEmpty())

        vm.onAction(HomeAction.Refresh)
        runCurrent()
        home.reads.last().response.complete(page("b-video", "b-next", 2))
        runCurrent()
        val result = vm.uiState.value.content as HomeContent.Feed
        assertEquals(listOf("b-video"), result.page.items.map { it.id })
        assertEquals("b-next", result.page.nextKey)
    }

    @Test fun signingOutRejectsALateAccountAppendDuringAndAfterTheGuestReadFails() = runTest {
        val home = Home()
        val vm = HomeViewModel(home, SavedStateHandle(), loadOnStart = true)
        vm.updateSession(true, 1, "avatar-a")
        runCurrent()
        home.reads.single().response.complete(page("a-video", "a-next"))
        runCurrent()
        vm.onAction(HomeAction.LoadNext)
        runCurrent()
        val oldAppend = home.reads.last()
        assertEquals("a-next", oldAppend.continuation)
        home.account = "guest"
        vm.updateSession(false, 2)
        assertEquals(HomeContent.Loading, vm.uiState.value.content)
        assertFalse(vm.uiState.value.signedInPreview)
        assertNull(vm.uiState.value.avatar)
        runCurrent()
        val guest = home.reads.last()
        assertEquals("guest", guest.account)
        assertNull(guest.continuation)
        guest.response.completeExceptionally(IOException("offline"))
        runCurrent()
        oldAppend.response.complete(page("late-a-video", "late-a-next"))
        runCurrent()
        assertEquals(HomeContent.Failed, vm.uiState.value.content)
        assertEquals(HomeOverlay.None, vm.uiState.value.overlay)
        assertEquals(3, home.reads.size)
    }

    @Test fun aRefreshFailureWithinTheSameSessionKeepsItsRowsAndCursor() = runTest {
        val home = Home()
        val vm = HomeViewModel(home, SavedStateHandle(), loadOnStart = true)
        vm.updateSession(true, 1)
        runCurrent()
        home.reads.single().response.complete(page("a-video", "a-next"))
        runCurrent()
        vm.updateSession(true, 1, "new-avatar-a")
        vm.onAction(HomeAction.Refresh)
        assertEquals(listOf("a-video"), (vm.uiState.value.content as HomeContent.Feed).page.items.map { it.id })
        runCurrent()
        home.reads.last().response.completeExceptionally(IOException("offline"))
        runCurrent()
        val retained = vm.uiState.value.content as HomeContent.Feed
        assertEquals(listOf("a-video"), retained.page.items.map { it.id })
        assertEquals("a-next", retained.page.nextKey)
        assertTrue(retained.refreshFailed)
        assertFalse(retained.refreshing)
        assertEquals(2, home.reads.size)
    }

    @Test fun theFirstIdentityBindingKeepsTheRestoredFilterAndExistingRead() = runTest {
        val home = Home()
        val saved = SavedStateHandle(mapOf("chip" to "Music charts", "catalog" to true))
        val vm = HomeViewModel(home, saved, loadOnStart = true)
        vm.updateSession(true, 1)
        runCurrent()
        assertEquals(1, home.reads.size)
        assertEquals("Music", home.reads.single().filter)
        assertEquals("Music", vm.uiState.value.selectedChip)
        home.reads.single().response.complete(page("a-video"))
        runCurrent()
        assertTrue(vm.uiState.value.content is HomeContent.Feed)
        assertEquals("Music", saved.get<String>("chip"))
    }

    @Test fun changingAccountRetiresPendingSaveDraftsAndLateWriteFeedback() = runTest {
        val home = Home()
        val saved = SavedStateHandle()
        val watchLaterGate = CompletableDeferred<Unit>()
        val createGate = CompletableDeferred<SaveChoice>()
        val saves = object : SaveRepository {
            override suspend fun choices(videoId: String) = listOf(SaveChoice("a-list", "A list", false))
            override suspend fun setContaining(playlistId: String, videoId: String, contains: Boolean) = Unit
            override suspend fun savePlaylistToLibrary(playlistId: String) = Unit
            override suspend fun saveWatchLater(videoId: String) = withContext(NonCancellable) { watchLaterGate.await() }
            override suspend fun create(title: String, description: String, videoId: String) =
                withContext(NonCancellable) { createGate.await() }
        }
        val vm = HomeViewModel(home, saved, loadOnStart = true, saveRepository = saves)
        vm.updateSession(true, 1)
        val notices = mutableListOf<AppNotice>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.actionNotices.toList(notices) }
        runCurrent()
        home.reads.single().response.complete(page("a-video", "a-next"))
        runCurrent()
        vm.onAction(HomeAction.OpenMenu("a-video"))
        vm.onAction(HomeAction.MenuSelected(FeedMenuAction.WatchLater))
        vm.onAction(HomeAction.OpenMenu("a-video"))
        vm.onAction(HomeAction.MenuSelected(FeedMenuAction.SaveToPlaylist))
        runCurrent()
        vm.onAction(HomeAction.OpenNewPlaylist)
        vm.onAction(HomeAction.SaveDraftChanged("A private draft", "A private description"))
        vm.onAction(HomeAction.SubmitNewPlaylist)
        runCurrent()
        assertTrue((vm.uiState.value.overlay as HomeOverlay.Save).pending)
        assertTrue(vm.writes.pending.value.isNotEmpty())
        home.account = "b"
        vm.updateSession(true, 2)
        assertEquals(HomeOverlay.None, vm.uiState.value.overlay)
        assertTrue(vm.writes.pending.value.isEmpty())
        assertNull(saved.get<String>("saveTitle"))
        assertNull(saved.get<String>("saveDescription"))
        assertNull(saved.get<Boolean>("newPlaylist"))
        runCurrent()
        home.reads.last().response.completeExceptionally(IOException("offline"))
        watchLaterGate.complete(Unit)
        createGate.complete(SaveChoice("late-a-list", "A private draft", true))
        runCurrent()
        assertEquals(HomeContent.Failed, vm.uiState.value.content)
        assertEquals(HomeOverlay.None, vm.uiState.value.overlay)
        assertTrue(vm.writes.pending.value.isEmpty())
        assertTrue(notices.isEmpty())
    }
}
