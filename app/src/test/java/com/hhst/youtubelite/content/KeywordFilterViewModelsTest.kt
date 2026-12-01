package com.hhst.youtubelite.content

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.hhst.youtubelite.comments.domain.CommentAction
import com.hhst.youtubelite.comments.domain.CommentAuthor
import com.hhst.youtubelite.comments.domain.CommentReply
import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.domain.CommentTarget
import com.hhst.youtubelite.comments.domain.CommentThread
import com.hhst.youtubelite.comments.domain.CommentsContent
import com.hhst.youtubelite.comments.domain.CommentsOverlay
import com.hhst.youtubelite.comments.domain.CommentsPage
import com.hhst.youtubelite.comments.domain.CommentsRepository
import com.hhst.youtubelite.comments.presentation.CommentsViewModel
import com.hhst.youtubelite.shorts.data.ShortsPreloader
import com.hhst.youtubelite.shorts.data.ShortsRepository
import com.hhst.youtubelite.shorts.data.ShortsScenario
import com.hhst.youtubelite.shorts.domain.ShortDetail
import com.hhst.youtubelite.shorts.domain.ShortItem
import com.hhst.youtubelite.shorts.domain.ShortsAction
import com.hhst.youtubelite.shorts.domain.ShortsContent
import com.hhst.youtubelite.shorts.domain.ShortsPage
import com.hhst.youtubelite.shorts.presentation.ShortsViewModel
import com.hhst.youtubelite.subscriptions.data.SubscriptionsFilter
import com.hhst.youtubelite.subscriptions.data.SubscriptionsRepository
import com.hhst.youtubelite.subscriptions.data.SubscriptionsScenario
import com.hhst.youtubelite.subscriptions.domain.SubscribedChannel
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsContent
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsPage
import com.hhst.youtubelite.subscriptions.presentation.SubscriptionsViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeywordFilterViewModelsTest {
    private val owners = ViewModelStore()
    @Before fun setup() {
        KeywordFilters.update(KeywordFilterRules())
        Dispatchers.setMain(StandardTestDispatcher())
    }
    @After fun cleanup() {
        owners.clear()
        KeywordFilters.update(KeywordFilterRules())
        Dispatchers.resetMain()
    }

    @Test fun translatedRepliesAndThreadsAreRemovedWithTheirOpenMenusAndTheirCursorSurvives() = runTest {
        KeywordFilters.update(KeywordFilterRules(true, listOf("hidden")))
        val author = CommentAuthor("Writer", "@writer", "")
        val parent = CommentThread("parent", author, "", "safe parent", "", 1,
            replies = listOf(CommentReply("reply", author, "", "safe reply", "")))
        val translations = mutableMapOf("reply" to CompletableDeferred<String>(), "parent" to CompletableDeferred<String>())
        val vm = CommentsViewModel(object : CommentsRepository {
            override val supportsTranslation = true
            override suspend fun comments(target: CommentTarget, sort: CommentSort, cursor: String?) =
                CommentsPage("1", listOf(parent), "tail")
            override suspend fun translate(target: CommentTarget, commentId: String, body: String, language: String) =
                translations.getValue(commentId).await()
        }, SavedStateHandle(), "video")
        owners.put("comments", vm)
        runCurrent()
        vm.onAction(CommentAction.OpenReplyMenu("parent", "reply"))
        vm.onAction(CommentAction.Translate("parent", "reply", "fr"))
        runCurrent()
        translations.getValue("reply").complete("hidden translated reply")
        runCurrent()
        val remaining = vm.uiState.value.content as CommentsContent.Ready
        assertEquals(listOf("parent"), remaining.threads.map { it.id })
        assertTrue(remaining.threads.single().replies.isEmpty())
        assertEquals(CommentsOverlay.None, vm.uiState.value.overlay)
        assertEquals("tail", remaining.nextCursor)

        vm.onAction(CommentAction.OpenThreadMenu("parent"))
        vm.onAction(CommentAction.Translate("parent", language = "fr"))
        runCurrent()
        translations.getValue("parent").complete("hidden translated parent")
        runCurrent()
        val empty = vm.uiState.value.content as CommentsContent.Ready
        assertTrue(empty.threads.isEmpty())
        assertEquals("tail", empty.nextCursor)
        assertEquals(CommentsOverlay.None, vm.uiState.value.overlay)
    }

    @Test fun changingRulesEvictsShortsAndPreloadsOnlyTheNextAllowedItem() = runTest {
        val items = listOf(short("a", "first"), short("b", "hidden second"), short("c", "third"))
        val warmed = mutableListOf<String?>()
        val selected = mutableListOf<String>()
        var cancelled = 0
        val preloader = object : ShortsPreloader {
            override fun select(videoId: String) { selected += videoId }
            override fun preload(videoId: String?) { warmed += videoId }
            override fun cancel() { cancelled++ }
        }
        val source = object : ShortsRepository {
            override suspend fun shorts() = ShortsPage(items)
            override suspend fun hydrate(itemId: String) = ShortDetail(items.single { it.id == itemId })
        }
        val vm = ShortsViewModel(FilteredShortsRepository(source), SavedStateHandle(), ShortsScenario.Content, "a", preloader = preloader)
        owners.put("shorts", vm)
        advanceUntilIdle()
        vm.onPlaybackReady("a")
        advanceUntilIdle()
        assertEquals(listOf("b"), warmed)
        KeywordFilters.update(KeywordFilterRules(true, listOf("hidden")))
        advanceUntilIdle()
        assertTrue(cancelled > 0)
        assertEquals(listOf("a", "c"), (vm.uiState.value.content as ShortsContent.Ready).page.items.map { it.id })
        warmed.clear()
        selected.clear()
        vm.onAction(ShortsAction.SelectItem("b"))
        assertEquals("a", vm.uiState.value.currentItemId)
        assertTrue(selected.isEmpty())
        vm.onPlaybackReady("a")
        advanceUntilIdle()
        assertEquals(listOf("c"), warmed)
    }

    @Test fun activeRulesHoldTheSeedAndRejectNewlyRevealedDetailsBeforeChoosingAnotherShort() = runTest {
        KeywordFilters.update(KeywordFilterRules(true, listOf("hidden")))
        val first = short("a", "visible title")
        val second = short("b", "allowed title")
        val gate = CompletableDeferred<ShortDetail>()
        val vm = ShortsViewModel(FilteredShortsRepository(object : ShortsRepository {
            override suspend fun shorts() = ShortsPage(listOf(first, second))
            override suspend fun hydrate(itemId: String) = if (itemId == "a") gate.await() else ShortDetail(second)
        }), SavedStateHandle(), ShortsScenario.Content, "a")
        owners.put("shorts", vm)
        assertNull(vm.uiState.value.currentItemId)
        vm.onAction(ShortsAction.SelectItem("a"))
        assertNull("Active filters require a visible page before accepting a selection", vm.uiState.value.currentItemId)
        runCurrent()
        assertFalse(vm.uiState.value.details.containsKey("a"))
        gate.complete(ShortDetail(first, description = "hidden description"))
        advanceUntilIdle()
        assertEquals("b", vm.uiState.value.currentItemId)
        assertEquals(listOf("b"), (vm.uiState.value.content as ShortsContent.Ready).page.items.map { it.id })
        assertTrue(vm.uiState.value.details.containsKey("b"))
    }

    @Test fun anEmptyShortsAppendRetainsTheNextCursorForAnExplicitLoadMore() = runTest {
        val calls = mutableListOf<String>()
        val vm = ShortsViewModel(object : ShortsRepository {
            override suspend fun shorts() = ShortsPage(listOf(short("a", "first")), "empty")
            override suspend fun shortsNext(cursor: String): ShortsPage {
                calls += cursor
                return if (cursor == "empty") ShortsPage(emptyList(), "more") else ShortsPage(listOf(short("b", "second")))
            }
        }, SavedStateHandle(), ShortsScenario.Content, "a")
        owners.put("shorts", vm)
        runCurrent()
        vm.onAction(ShortsAction.LoadMore)
        runCurrent()
        assertEquals("more", (vm.uiState.value.content as ShortsContent.Ready).page.nextKey)
        assertTrue(vm.uiState.value.filterPagePending)
        vm.onAction(ShortsAction.LoadMore)
        runCurrent()
        assertEquals(listOf("empty", "more"), calls)
        assertEquals(listOf("a", "b"), (vm.uiState.value.content as ShortsContent.Ready).page.items.map { it.id })
        assertNull((vm.uiState.value.content as ShortsContent.Ready).page.nextKey)
    }

    @Test fun aSavedBlockedSubscriptionChannelReturnsToTheGeneralFeedInsteadOfFailingEveryRefresh() = runTest {
        KeywordFilters.update(KeywordFilterRules(true, listOf("hidden author")))
        var reads = 0
        val saved = SavedStateHandle(mapOf("selectedChannelId" to "channel", "selectedChannelName" to "Hidden author"))
        val vm = SubscriptionsViewModel(object : SubscriptionsRepository {
            override suspend fun subscriptions(filter: SubscriptionsFilter, continuation: String?): SubscriptionsPage {
                reads++
                return SubscriptionsPage(emptyList(), emptyList())
            }
            override suspend fun channelSubscriptions(channel: SubscribedChannel, filter: SubscriptionsFilter,
                continuation: String?): SubscriptionsPage = error("A hidden restored author must not start a channel read")
        }, saved, SubscriptionsScenario.Content, signedIn = true)
        owners.put("subscriptions", vm)
        advanceUntilIdle()
        assertNull(vm.uiState.value.selectedChannel)
        assertNull(saved.get<String>("selectedChannelId"))
        assertEquals(1, reads)
        assertTrue(vm.uiState.value.content is SubscriptionsContent.Feed)
    }

    private fun short(id: String, title: String) = ShortItem(id, title, "Writer", "channel", "", "", "", "")
}
