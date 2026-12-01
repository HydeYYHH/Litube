package com.hhst.youtubelite.home

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.core.ContentSnapshots
import com.hhst.youtubelite.home.domain.*
import com.hhst.youtubelite.home.presentation.HomeSnapshotIdentity
import com.hhst.youtubelite.home.presentation.HomeViewModel
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HomeSnapshotFirstTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var previousRules: KeywordFilterRules
    private val owner = HomeSnapshotIdentity("account-a:brand-a", "en", "US")

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        previousRules = KeywordFilters.state.value.rules
        KeywordFilters.update(KeywordFilterRules())
    }

    @After fun cleanup() {
        KeywordFilters.update(previousRules)
        Dispatchers.resetMain()
    }

    private fun row(id: String) = FeedItem.Video(id, id, "Author", "1K views", "art", "1:00", "channel")
    private fun store(clock: () -> Long = System::currentTimeMillis) = ContentSnapshots(temporary.newFolder(), clock)
    private fun capture(store: ContentSnapshots, items: List<FeedItem>, identity: HomeSnapshotIdentity = owner, filter: String = "All") =
        store.write(HomeSnapshotIdentity.KIND, identity.owner, identity.query(filter), items, FeedItem::class.java)
    private fun read(store: ContentSnapshots, identity: HomeSnapshotIdentity = owner, filter: String = "All") =
        store.read(HomeSnapshotIdentity.KIND, identity.owner, identity.query(filter), FeedItem::class.java)
    private fun repository(loader: suspend (String) -> HomePage) = object : HomeRepository {
        override val filters = listOf("All", "Music")
        override suspend fun loadHome(filter: String, continuation: String?) = loader(filter)
    }

    @Test fun allCardKindsPaintBeforeTheNetworkWithoutTokensOrPaginationAndStayPlayable() = runTest {
        val snapshots = store()
        val first = row("cached").copy(notInterestedToken = "private-action", dontRecommendToken = "private-channel-action",
            feedbackGeneration = 9, menuEndpoint = FeedMenuEndpoint("panel", "private-params"))
        val items = listOf(first,
            FeedItem.Mix("mix", "Mix", "Authors", "art", ThumbnailPalette(1, 2)),
            FeedItem.Playlist(PlaylistSummary("playlist", "Playlist", "Owner", "channel", 3, "art", "", null)),
            FeedItem.Shorts("shorts", listOf(row("short").copy(short = true))),
            FeedItem.Post("post", "Author", "Today", "Text", "avatar", listOf("image"), "1", "2"))
        capture(snapshots, items)
        val response = CompletableDeferred<HomePage>()
        var calls = 0
        val vm = HomeViewModel(repository { calls++; response.await() }, SavedStateHandle(), loadOnStart = true,
            snapshots = snapshots, seedDispatcher = StandardTestDispatcher(testScheduler), snapshotIdentity = { owner })
        runCurrent()
        val cached = vm.uiState.value.content as HomeContent.Feed
        assertEquals(items.map { it.id }, cached.page.items.map { it.id })
        assertEquals(items.map { it::class }, cached.page.items.map { it::class })
        assertTrue(cached.refreshing)
        assertNull(cached.page.nextKey)
        val video = cached.page.items.first() as FeedItem.Video
        assertNull(video.notInterestedToken)
        assertNull(video.dontRecommendToken)
        assertNull(video.feedbackGeneration)
        assertNull(video.menuEndpoint)
        assertEquals(1, calls)
        vm.onAction(HomeAction.Navigate(HomeNavigationRequest.Watch(video.id)))
        assertEquals(HomeNavigationRequest.Watch("cached"), vm.navigationRequests.first())
        response.complete(HomePage(listOf(row("fresh")), nextKey = "new-server-cursor"))
        advanceUntilIdle()
        val fresh = vm.uiState.value.content as HomeContent.Feed
        assertEquals(listOf("fresh"), fresh.page.items.map { it.id })
        assertEquals("new-server-cursor", fresh.page.nextKey)
        assertFalse(fresh.refreshing)
        assertEquals(listOf("fresh"), read(snapshots)!!.map { it.id })
    }

    @Test fun ownerLocaleAndFilterMustAllMatchTheCapture() = runTest {
        val snapshots = store()
        capture(snapshots, listOf(row("private")))
        val identities = listOf(owner.copy(owner = "account-b:brand-b"), owner.copy(language = "zh"), owner.copy(region = "GB"))
        identities.forEach { identity ->
            val response = CompletableDeferred<HomePage>()
            val vm = HomeViewModel(repository { response.await() }, SavedStateHandle(), loadOnStart = true,
                snapshots = snapshots, seedDispatcher = StandardTestDispatcher(testScheduler), snapshotIdentity = { identity })
            runCurrent()
            assertEquals(HomeContent.Loading, vm.uiState.value.content)
            response.complete(HomePage(emptyList()))
            advanceUntilIdle()
        }
        val response = CompletableDeferred<HomePage>()
        val vm = HomeViewModel(repository { response.await() }, SavedStateHandle(mapOf("chip" to "Music")), loadOnStart = true,
            snapshots = snapshots, seedDispatcher = StandardTestDispatcher(testScheduler), snapshotIdentity = { owner })
        runCurrent()
        assertEquals(HomeContent.Loading, vm.uiState.value.content)
        response.complete(HomePage(emptyList()))
        advanceUntilIdle()
    }

    @Test fun privateOrPendingIdentityReadsAndWritesNoSnapshot() = runTest {
        val snapshots = store()
        capture(snapshots, listOf(row("retained")))
        val response = CompletableDeferred<HomePage>()
        val vm = HomeViewModel(repository { response.await() }, SavedStateHandle(), loadOnStart = true,
            snapshots = snapshots, seedDispatcher = StandardTestDispatcher(testScheduler), snapshotIdentity = { null })
        runCurrent()
        assertEquals(HomeContent.Loading, vm.uiState.value.content)
        response.complete(HomePage(listOf(row("private-session"))))
        advanceUntilIdle()
        assertEquals(listOf("retained"), read(snapshots)!!.map { it.id })
    }

    @Test fun aLateDiskReadCannotReplaceAnHonestEmptyNetworkResponse() = runTest {
        val snapshots = store()
        capture(snapshots, listOf(row("old")))
        val diskScheduler = TestCoroutineScheduler()
        val response = CompletableDeferred<HomePage>()
        val vm = HomeViewModel(repository { response.await() }, SavedStateHandle(), loadOnStart = true,
            snapshots = snapshots, seedDispatcher = StandardTestDispatcher(diskScheduler), snapshotIdentity = { owner })
        runCurrent()
        response.complete(HomePage(emptyList()))
        runCurrent()
        assertTrue(vm.uiState.value.content is HomeContent.Empty)
        diskScheduler.advanceUntilIdle()
        runCurrent()
        assertTrue(vm.uiState.value.content is HomeContent.Empty)
        assertNull(read(snapshots))
    }

    @Test fun identitySwitchCancelsTheOldSeedAndNeverPublishesItsPrivateRows() = runTest {
        val snapshots = store()
        capture(snapshots, listOf(row("account-a-private")))
        var identity = owner
        var account = "a"
        val responses = mutableListOf<CompletableDeferred<HomePage>>()
        val diskScheduler = TestCoroutineScheduler()
        val vm = HomeViewModel(repository {
            CompletableDeferred<HomePage>().also(responses::add).await()
        }, SavedStateHandle(), loadOnStart = true, snapshots = snapshots, accountKey = { account },
            seedDispatcher = StandardTestDispatcher(diskScheduler), snapshotIdentity = { identity })
        vm.updateSession(true, 1)
        runCurrent()
        identity = owner.copy(owner = "account-b:brand-b")
        account = "b"
        vm.updateSession(true, 2)
        runCurrent()
        diskScheduler.advanceUntilIdle()
        runCurrent()
        assertEquals(HomeContent.Loading, vm.uiState.value.content)
        responses.last().completeExceptionally(IOException("offline"))
        runCurrent()
        diskScheduler.advanceUntilIdle()
        runCurrent()
        assertEquals(HomeContent.Failed, vm.uiState.value.content)
        responses.first().complete(HomePage(listOf(row("late-a"))))
        runCurrent()
        assertEquals(HomeContent.Failed, vm.uiState.value.content)
    }

    @Test fun failedBackgroundRefreshKeepsRowsAndAUserRetryCanReplaceThem() = runTest {
        val snapshots = store()
        capture(snapshots, listOf(row("cached")))
        val responses = mutableListOf<CompletableDeferred<HomePage>>()
        val vm = HomeViewModel(repository { CompletableDeferred<HomePage>().also(responses::add).await() },
            SavedStateHandle(), loadOnStart = true, snapshots = snapshots,
            seedDispatcher = StandardTestDispatcher(testScheduler), snapshotIdentity = { owner })
        runCurrent()
        vm.onAction(HomeAction.Refresh)
        runCurrent()
        assertEquals("The automatic fresh request is already in flight", 1, responses.size)
        responses.single().completeExceptionally(IOException("offline"))
        advanceUntilIdle()
        assertTrue((vm.uiState.value.content as HomeContent.Feed).refreshFailed)
        vm.onAction(HomeAction.Refresh)
        runCurrent()
        val retained = vm.uiState.value.content as HomeContent.Feed
        assertEquals(listOf("cached"), retained.page.items.map { it.id })
        assertTrue(retained.refreshing)
        assertTrue(retained.userRefresh)
        responses.last().complete(HomePage(listOf(row("fresh"))))
        advanceUntilIdle()
        assertEquals(listOf("fresh"), (vm.uiState.value.content as HomeContent.Feed).page.items.map { it.id })
    }

    @Test fun expiredSnapshotsAndNewKeywordFiltersCannotPaintOldRows() = runTest {
        var now = 1_000L
        val snapshots = store { now }
        capture(snapshots, listOf(row("old")))
        now += 73 * 60 * 60 * 1000L
        val response = CompletableDeferred<HomePage>()
        val vm = HomeViewModel(repository { response.await() }, SavedStateHandle(), loadOnStart = true,
            snapshots = snapshots, seedDispatcher = StandardTestDispatcher(testScheduler), snapshotIdentity = { owner })
        runCurrent()
        assertEquals(HomeContent.Loading, vm.uiState.value.content)
        response.complete(HomePage(emptyList()))
        advanceUntilIdle()
        capture(snapshots, listOf(row("blocked")))
        KeywordFilters.update(KeywordFilterRules(true, listOf("blocked")))
        val next = CompletableDeferred<HomePage>()
        val filteredVm = HomeViewModel(repository { next.await() }, SavedStateHandle(), loadOnStart = true,
            snapshots = snapshots, seedDispatcher = StandardTestDispatcher(testScheduler), snapshotIdentity = { owner })
        runCurrent()
        assertEquals(HomeContent.Loading, filteredVm.uiState.value.content)
        next.complete(HomePage(emptyList()))
        advanceUntilIdle()
    }
}
