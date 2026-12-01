package com.hhst.youtubelite.notifications

import androidx.lifecycle.viewModelScope

import com.liskovsoft.youtubeapi.videoinfo.V2.Notice
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticeDestination
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticePage
import com.liskovsoft.youtubeapi.videoinfo.V2.notices
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsViewModelTest {
    @Before fun setup() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    private val models = mutableListOf<NotificationsViewModel>()
    @After fun cleanup() {
        models.forEach { it.viewModelScope.cancel() }
        KeywordFilters.update(KeywordFilterRules())
        Dispatchers.resetMain()
    }
    private fun model(repository: NotificationsRepository, signedIn: Boolean, generation: Long) =
        NotificationsViewModel(repository, signedIn, generation).also(models::add)
    private val notice get() = notices(NotificationsRepositoryTest.inbox).single()

    @Test fun keywordChangesRefilterStoredRowsAndBlockRetiredNavigationWithoutLosingTheCursor() = runTest {
        val blocked = notice.copy(id = "blocked", title = "Muted topic")
        val visible = notice.copy(id = "visible", title = "Another topic", message = "", author = "Channel")
        var reads = 0
        var writes = 0
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?): NoticePage {
                reads++
                return if (continuation == null) NoticePage(listOf(blocked), "next")
                    else NoticePage(listOf(visible), null)
            }
            override suspend fun markRead(notice: Notice, generation: Long) { writes++ }
        }
        val model = model(repository, true, 1)
        val destinations = mutableListOf<NotificationsViewModel.Destination>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.destinations.collect { destinations += it } }
        KeywordFilters.update(KeywordFilterRules(true, listOf("muted")))
        runCurrent()
        assertTrue(model.uiState.value.notices.isEmpty())
        assertEquals("next", model.uiState.value.nextKey)
        model.open(blocked)
        model.markRead(blocked)
        assertEquals(0, writes)
        assertTrue(destinations.isEmpty())
        model.next()
        assertEquals(listOf("visible"), model.uiState.value.notices.map { it.id })
        KeywordFilters.update(KeywordFilterRules())
        runCurrent()
        assertEquals(listOf("blocked", "visible"), model.uiState.value.notices.map { it.id })
        assertEquals(2, reads)
    }

    @Test fun anonymousDoesNoIoAndPaginationDeduplicatesAndStopsRepeatedCursors() {
        var reads = 0
        val item = notice
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?): NoticePage {
                reads++
                return if (continuation == null) NoticePage(listOf(item), "next")
                    else NoticePage(listOf(item.copy(read = true, message = "Updated summary"), item.copy(id = "second")), "next")
            }
        }
        val model = model(repository, false, 1)
        assertEquals(0, reads)
        model.updateSession(true, 2)
        assertEquals(1, reads)
        model.next()
        assertEquals(2, model.uiState.value.notices.size)
        assertEquals(listOf("notice", "second"), model.uiState.value.notices.map { it.id })
        assertEquals(true, model.uiState.value.notices.first().read)
        assertEquals("Updated summary", model.uiState.value.notices.first().message)
        assertNull(model.uiState.value.nextKey)
        model.next()
        assertEquals(2, reads)
    }

    @Test fun refreshingStaleNoticesKeepsExistingRowsVisible() = runTest {
        val refreshed = CompletableDeferred<NoticePage>()
        val item = notice
        var reads = 0
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?): NoticePage =
                if (++reads == 1) NoticePage(listOf(item), "next") else refreshed.await()
        }
        val model = model(repository, true, 1)
        model.refreshIfStale(Long.MAX_VALUE)
        assertTrue(model.uiState.value.loading)
        assertTrue(model.uiState.value.loaded)
        assertEquals(listOf(item), model.uiState.value.notices)
        refreshed.complete(NoticePage(emptyList(), null))
        runCurrent()
        assertFalse(model.uiState.value.loading)
        assertTrue(model.uiState.value.notices.isEmpty())
    }

    @Test fun refreshedPayloadsKeepTheirPositionAndConfirmedOrPendingActions() = runTest {
        val pending = notice.copy(id = "pending")
        val hidden = notice.copy(id = "hidden")
        val read = notice.copy(id = "read")
        val updatedPending = pending.copy(message = "Updated pending summary")
        val updatedRead = read.copy(message = "Updated read summary", read = false)
        val pendingWrite = CompletableDeferred<Unit>()
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) =
                if (continuation == null) NoticePage(listOf(pending, hidden, read), "next")
                else NoticePage(listOf(updatedRead, updatedPending, hidden.copy(), notice.copy(id = "last")), null)

            override suspend fun markRead(notice: Notice, generation: Long) {
                if (notice.id == "pending") pendingWrite.await()
            }
        }
        val model = model(repository, true, 1)
        model.hide(hidden)
        model.markRead(read)
        model.markRead(pending)
        model.next()
        val state = model.uiState.value
        assertEquals(listOf("pending", "read", "last"), state.notices.map { it.id })
        assertSame(updatedPending, state.notices.first())
        assertEquals("Updated read summary", state.notices[1].message)
        assertEquals(true, state.notices[1].read)
        assertEquals(setOf(pending), state.pending)
        pendingWrite.complete(Unit)
        runCurrent()
        assertTrue(model.uiState.value.pending.isEmpty())
        assertEquals(true, model.uiState.value.notices.first().read)
        assertEquals(listOf("pending", "read", "last"), model.uiState.value.notices.map { it.id })
    }

    @Test fun anEmptyPageCursorCycleStopsWithoutDroppingTheLastSuccessfulPage() {
        val calls = mutableListOf<String?>()
        val item = notice
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?): NoticePage {
                calls += continuation
                return when (continuation) {
                    null -> NoticePage(listOf(item), "first")
                    "first" -> NoticePage(emptyList(), "second")
                    "second" -> NoticePage(emptyList(), "first")
                    else -> error("Unexpected fixture cursor")
                }
            }
        }
        val model = model(repository, true, 1)
        model.next()
        model.next()
        model.next()
        assertEquals(listOf(null, "first", "second"), calls)
        assertEquals(listOf(item), model.uiState.value.notices)
        assertNull(model.uiState.value.nextKey)
        assertFalse(model.uiState.value.moreFailed)
    }

    @Test fun independentIdlessEventsSurviveOverlappingPagesAndOnlyTheSelectedEventIsHidden() {
        val first = notice.copy(id = null, hideKey = "hide-first")
        val second = notice.copy(id = "", hideKey = "hide-second")
        val third = notice.copy(id = "", hideKey = "hide-third")
        val hidden = mutableListOf<Notice>()
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) =
                if (continuation == null) NoticePage(listOf(first, second), "next")
                else NoticePage(listOf(first.copy(), second.copy(), third), null)
            override suspend fun hide(notice: Notice, generation: Long) { hidden += notice }
        }
        val model = model(repository, true, 1)
        assertEquals(listOf("hide-first", "hide-second"), model.uiState.value.notices.map { it.hideKey })
        model.next()
        assertEquals(listOf("hide-first", "hide-second", "hide-third"), model.uiState.value.notices.map { it.hideKey })
        model.hide(model.uiState.value.notices[1])
        assertEquals(listOf(second), hidden)
        assertEquals(listOf("hide-first", "hide-third"), model.uiState.value.notices.map { it.hideKey })
        model.refresh()
        assertEquals(listOf("hide-first"), model.uiState.value.notices.map { it.hideKey })
    }

    @Test fun equalLookingEventsWithoutAnyStableServerIdentityAreNotGuessedToBeDuplicates() {
        val first = notice.copy(id = null, hideKey = null, readCommand = null)
        val second = first.copy()
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) =
                if (continuation == null) NoticePage(listOf(first, second), "next")
                else NoticePage(listOf(first, second), null)
        }
        val model = model(repository, true, 1)
        assertEquals(2, model.uiState.value.notices.size)
        assertTrue(model.uiState.value.notices[0] === first)
        assertTrue(model.uiState.value.notices[1] === second)
        model.next()
        assertEquals(2, model.uiState.value.notices.size)
    }

    @Test fun idlessRowsSharingOpaqueCommandsKeepTheirReadAndHideStateSeparate() {
        val first = notice.copy(id = null, hideKey = "shared-menu", message = "First update")
        val second = notice.copy(id = null, hideKey = "shared-menu", message = "Second update",
            videoId = null, destination = NoticeDestination.Post("UgkxFixtureNotification", null))
        assertNotNull(first.readCommand)
        assertNotSame(first.readCommand, second.readCommand)
        val reads = mutableListOf<Notice>()
        val hides = mutableListOf<Notice>()
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) = NoticePage(listOf(first, second), null)
            override suspend fun markRead(notice: Notice, generation: Long) { reads += notice }
            override suspend fun hide(notice: Notice, generation: Long) { hides += notice }
        }
        val model = model(repository, true, 1)
        assertEquals(listOf("First update", "Second update"), model.uiState.value.notices.map { it.message })
        model.markRead(first)
        assertEquals(listOf(true, false), model.uiState.value.notices.map { it.read })
        val readCopy = model.uiState.value.notices.first()
        assertSame(first.readCommand, readCopy.readCommand)
        model.hide(readCopy)
        assertSame(second, model.uiState.value.notices.single())
        assertEquals(listOf(first), reads)
        assertEquals(listOf(readCopy), hides)
        model.refresh()
        assertSame(second, model.uiState.value.notices.single())
        assertEquals(false, model.uiState.value.notices.single().read)
    }

    @Test fun idlessPagesWithEqualOpaqueCommandsPreserveBothEventsAndThePendingWrite() = runTest {
        val first = notice.copy(id = null, hideKey = "shared-menu", message = "First update")
        val second = notice.copy(id = null, hideKey = "shared-menu", message = "Second update",
            videoId = null, destination = NoticeDestination.Post("UgkxFixtureNotification", null))
        assertNotSame(first.readCommand, second.readCommand)
        val pending = CompletableDeferred<Unit>()
        val reads = mutableListOf<Notice>()
        val hides = mutableListOf<Notice>()
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) =
                if (continuation == null) NoticePage(listOf(first), "next") else NoticePage(listOf(second), null)
            override suspend fun markRead(notice: Notice, generation: Long) { reads += notice; pending.await() }
            override suspend fun hide(notice: Notice, generation: Long) { hides += notice }
        }
        val model = model(repository, true, 1)
        model.markRead(first)
        model.next()
        assertEquals(listOf(first, second), model.uiState.value.notices)
        assertEquals(setOf(first), model.uiState.value.pending)
        model.hide(second)
        assertSame(first, model.uiState.value.notices.single())
        pending.complete(Unit)
        runCurrent()
        assertTrue(model.uiState.value.pending.isEmpty())
        assertEquals(true, model.uiState.value.notices.single().read)
        assertEquals(listOf(first), reads)
        assertEquals(listOf(second), hides)
    }

    @Test fun markingAnIdlessEventReadDoesNotMarkItsMatchingSummaryAndSurvivesRefresh() {
        val first = notice.copy(id = null, hideKey = "hide-first")
        val second = notice.copy(id = null, hideKey = "hide-second")
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) = NoticePage(listOf(first, second), null)
        }
        val model = model(repository, true, 1)
        model.markRead(first)
        assertEquals(listOf(true, false), model.uiState.value.notices.map { it.read })
        model.refresh()
        assertEquals(listOf(true, false), model.uiState.value.notices.map { it.read })
    }

    @Test fun anOldAccountsLateReadCannotPublishIntoTheNewInbox() {
        val blocked = CompletableDeferred<NoticePage>()
        val current = notice.copy(id = "new")
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) =
                if (generation == 1L) withContext(NonCancellable) { blocked.await() }
                else NoticePage(listOf(current), null)
        }
        val model = model(repository, true, 1)
        model.updateSession(true, 2)
        assertEquals("new", model.uiState.value.notices.single().id)
        blocked.complete(NoticePage(listOf(notice), "old-cursor"))
        assertEquals("new", model.uiState.value.notices.single().id)
        assertNull(model.uiState.value.nextKey)
        assertFalse(model.uiState.value.loading)
    }

    @Test fun failedWritesStayRetryableAndARefreshCannotUndoConfirmedReadOrDismissal() {
        val item = notice
        val refreshed = CompletableDeferred<NoticePage>()
        var loads = 0
        var mutations = 0
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) =
                if (loads++ == 0) NoticePage(listOf(item), null) else refreshed.await()
            override suspend fun markRead(notice: Notice, generation: Long) {
                if (mutations++ == 0) throw IllegalStateException("Fixture rejection")
            }
        }
        val model = model(repository, true, 1)
        model.markRead(item)
        assertEquals(false, model.uiState.value.notices.single().read)
        assertNotNull(model.uiState.value.failedAction)
        assertTrue(model.uiState.value.pending.isEmpty())
        model.retryAction()
        assertEquals(true, model.uiState.value.notices.single().read)
        assertNull(model.uiState.value.failedAction)
        model.refresh()
        model.hide(model.uiState.value.notices.single())
        refreshed.complete(NoticePage(listOf(item), null))
        assertTrue(model.uiState.value.notices.isEmpty())
        assertFalse(model.uiState.value.loading)
    }

    @Test fun retiredRowCallbacksCannotUseTheNextAccountsMatchingNotice() {
        val old = notice
        val replacement = old.copy()
        var mutations = 0
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) =
                NoticePage(listOf(if (generation == 1L) old else replacement), null)
            override suspend fun markRead(notice: Notice, generation: Long) { mutations++ }
        }
        val model = model(repository, true, 1)
        model.updateSession(true, 2)
        model.markRead(old)
        model.open(old)
        assertEquals(0, mutations)
        assertEquals(false, model.uiState.value.notices.single().read)
        model.markRead(replacement)
        assertEquals(1, mutations)
        assertEquals(true, model.uiState.value.notices.single().read)
    }

    @Test fun everyDeclaredTargetNavigatesWithoutWaitingForTheReadWriteAndKeepsItsGeneration() = runTest {
        val targets = listOf(
            NoticeDestination.Video("aaaaaaaaaaa", 27), NoticeDestination.Short("bbbbbbbbbbb"),
            NoticeDestination.Channel("UC_x5XG1OV2P6uZZ5FSM9Ttw"), NoticeDestination.Playlist("PLfixture"),
            NoticeDestination.Post("UgkxFixture123", null)
        )
        val rows = targets.mapIndexed { index, target -> notice.copy(id = "target-$index", destination = target) }
        val blocked = CompletableDeferred<Unit>()
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) = NoticePage(rows, null)
            override suspend fun markRead(notice: Notice, generation: Long) { blocked.await() }
        }
        val model = model(repository, true, 7)
        val events = mutableListOf<NotificationsViewModel.Destination>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.destinations.collect { events += it } }
        rows.forEach(model::open)
        assertEquals(targets, events.map { it.target })
        assertTrue(events.all { it.generation == 7L })
        assertEquals(rows.size, model.uiState.value.pending.size)
        blocked.complete(Unit)
    }

    @Test fun anUnknownTargetAndARetiredAccountsRowCannotEnqueueNavigation() = runTest {
        val old = notice
        val unknown = notice.copy(id = "unknown", videoId = null, destination = null)
        val replacement = old.copy()
        val repository = object : BaseRepository() {
            override suspend fun page(generation: Long, continuation: String?) =
                NoticePage(if (generation == 1L) listOf(old, unknown) else listOf(replacement), null)
        }
        val model = model(repository, true, 1)
        val events = mutableListOf<NotificationsViewModel.Destination>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.destinations.collect { events += it } }
        model.open(unknown)
        model.updateSession(true, 2)
        model.open(old)
        assertTrue(events.isEmpty())
        model.open(replacement)
        assertEquals(listOf(NotificationsViewModel.Destination(replacement.destination!!, 2)), events)
    }

    private open class BaseRepository : NotificationsRepository {
        override suspend fun count(generation: Long) = 0L
        override suspend fun page(generation: Long, continuation: String?) = NoticePage(emptyList(), null)
        override suspend fun markRead(notice: Notice, generation: Long) = Unit
        override suspend fun hide(notice: Notice, generation: Long) = Unit
    }
}
