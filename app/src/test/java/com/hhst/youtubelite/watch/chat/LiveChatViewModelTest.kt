package com.hhst.youtubelite.watch.chat

import androidx.lifecycle.viewModelScope

import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.liskovsoft.youtubeapi.videoinfo.V2.ChatAction
import com.liskovsoft.youtubeapi.videoinfo.V2.ChatMessage
import com.liskovsoft.youtubeapi.videoinfo.V2.ChatPage
import com.liskovsoft.youtubeapi.videoinfo.V2.ChatRemoval
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveChatViewModelTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    private val models = mutableListOf<LiveChatViewModel>()
    @After fun cleanup() {
        models.forEach { it.viewModelScope.cancel() }
        KeywordFilters.update(KeywordFilterRules())
        Dispatchers.resetMain()
    }
    private fun model(gateway: LiveChatGateway?, signedIn: Boolean = true) =
        LiveChatViewModel(gateway, signedIn).also(models::add)

    private class FakeGateway : LiveChatGateway {
        val pages = ArrayDeque<ChatPage>()
        var listenError: Exception? = null
        var sendError: Exception? = null
        val sent = mutableListOf<Pair<String, String>>()
        var listenCalls = 0
        var initialSendParams: String? = "send-params"
        var readGate: CompletableDeferred<Unit>? = null
        var sendGate: CompletableDeferred<Unit>? = null
        var receive: ((ChatPage) -> Unit)? = null

        override suspend fun listen(key: String, onPage: (ChatPage) -> Unit) {
            listenCalls++
            receive = onPage
            readGate?.await()
            listenError?.let { throw it }
            onPage(ChatPage(emptyList(), emptyList(), null, 1000, sendParams = initialSendParams))
            while (pages.isNotEmpty()) onPage(pages.removeFirst())
            awaitCancellation()
        }

        override suspend fun send(continuation: String, key: String, text: String) {
            sendError?.let { throw it }
            sendGate?.await()
            sent += key to text
        }
    }

    private fun message(id: String, text: String = "msg $id") =
        ChatMessage(id, "author-$id", text, null, null, "liveChatTextMessageRenderer")

    private fun page(vararg messages: ChatMessage, removals: List<ChatRemoval> = emptyList()) =
        ChatPage(messages.toList(), removals, null, 1000,
            messages.map { ChatAction.Add(it) } + removals.map { ChatAction.Remove(it) })

    @Test fun keywordFilteringOnlyAffectsRenderedMessagesAndKeepsModerationOrderAndTheComposer() = runTest {
        val gateway = FakeGateway().apply {
            pages += page(message("text", "Muted text"), message("author").copy(author = "Muted author"), message("visible"))
        }
        val vm = model(gateway)
        vm.open("key")
        advanceUntilIdle()
        KeywordFilters.update(KeywordFilterRules(true, listOf("muted")))
        advanceUntilIdle()
        fun ids() = (vm.uiState.value.content as LiveChatContent.Ready).messages.map { it.id }
        assertEquals(listOf("visible"), ids())
        gateway.receive!!(page(message("visible"), message("new"), removals = listOf(ChatRemoval("text", null))))
        advanceUntilIdle()
        assertEquals(listOf("visible", "new"), ids())
        vm.onAction(LiveChatAction.DraftChanged("Muted draft"))
        assertEquals("Muted draft", vm.uiState.value.draft)
        assertTrue(vm.uiState.value.canSend)
        KeywordFilters.update(KeywordFilterRules())
        advanceUntilIdle()
        assertEquals(listOf("author", "visible", "new"), ids())
        assertEquals(1, gateway.listenCalls)
        assertTrue(gateway.sent.isEmpty())
        vm.close()
    }

    @Test fun streamMessagesAppearDeduplicatedAndRemovalsApply() = runTest {
        val gateway = FakeGateway()
        gateway.pages += page(message("a"), message("b"))
        gateway.pages += page(message("a"), message("c"), removals = listOf(ChatRemoval("b", null)))
        val vm = model(gateway)
        vm.open("key")
        advanceUntilIdle()
        val content = vm.uiState.value.content
        assertTrue(content is LiveChatContent.Ready)
        assertEquals(listOf("a", "c"), (content as LiveChatContent.Ready).messages.map { it.id })
        vm.close()
    }

    @Test fun listenFailuresShowTheRetryableError() = runTest {
        val gateway = FakeGateway().apply { listenError = RuntimeException("offline") }
        val vm = model(gateway)
        vm.open("key")
        advanceUntilIdle()
        assertEquals(LiveChatContent.Failed, vm.uiState.value.content)
        gateway.listenError = null
        gateway.pages += page(message("a"))
        vm.onAction(LiveChatAction.Retry)
        advanceUntilIdle()
        assertEquals(2, gateway.listenCalls)
        assertTrue(vm.uiState.value.content is LiveChatContent.Ready)
        vm.close()
    }

    @Test fun sendingClearsTheDraftAndHitsTheGateway() = runTest {
        val gateway = FakeGateway()
        val vm = model(gateway, signedIn = true)
        vm.open("key")
        advanceUntilIdle()
        vm.onAction(LiveChatAction.DraftChanged("  hello chat  "))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf("send-params" to "hello chat"), gateway.sent)
        assertEquals("", vm.uiState.value.draft)
        assertFalse(vm.uiState.value.sending)
        vm.close()
    }

    @Test fun signedOutSendsRouteToTheSignInNotice() = runTest {
        val gateway = FakeGateway()
        val vm = model(gateway, signedIn = false)
        vm.open("key")
        vm.onAction(LiveChatAction.DraftChanged("hello"))
        val notices = mutableListOf<AppNotice>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.actionNotices.collect { notices += it } }
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf(AppNotice.SignIn), notices)
        assertTrue(gateway.sent.isEmpty())
        vm.close()
    }

    @Test fun authFailuresFromTheGatewayAlsoRouteToSignIn() = runTest {
        val gateway = FakeGateway().apply { sendError = SignInRequiredException() }
        val vm = model(gateway, signedIn = true)
        vm.open("key")
        advanceUntilIdle()
        vm.onAction(LiveChatAction.DraftChanged("hello"))
        val notices = mutableListOf<AppNotice>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.actionNotices.collect { notices += it } }
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf(AppNotice.SignIn), notices)
        assertEquals("hello", vm.uiState.value.draft)
        vm.close()
    }

    @Test fun genericSendFailuresKeepTheDraftAndNotify() = runTest {
        val gateway = FakeGateway().apply { sendError = RuntimeException("offline") }
        val vm = model(gateway, signedIn = true)
        vm.open("key")
        advanceUntilIdle()
        vm.onAction(LiveChatAction.DraftChanged("hello"))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals("hello", vm.uiState.value.draft)
        assertFalse(vm.uiState.value.sending)
        val notice = withTimeoutOrNull(1_000) { vm.actionNotices.first() }
        assertTrue(notice is AppNotice.Failure)
        vm.close()
    }

    @Test fun webAuthorizationIsLazyKeepsDraftAndNeverAutomaticallyPosts() = runTest {
        val gateway = FakeGateway().apply { sendError = ChatAuthorizationRequiredException() }
        val vm = model(gateway)
        val requests = mutableListOf<Long>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.authorizationRequests.collect { requests += it } }
        vm.open("key")
        advanceUntilIdle()
        assertTrue(requests.isEmpty())
        vm.onAction(LiveChatAction.DraftChanged("keep this draft"))
        advanceUntilIdle()
        assertTrue(requests.isEmpty())
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(1, requests.size)
        assertTrue(vm.authorizationIsCurrent(requests.single()))
        assertEquals("keep this draft", vm.uiState.value.draft)
        assertTrue(vm.uiState.value.signedIn)
        assertFalse(vm.uiState.value.sending)
        gateway.sendError = null
        advanceUntilIdle()
        assertTrue(gateway.sent.isEmpty())
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf("send-params" to "keep this draft"), gateway.sent)
        vm.close()
        assertFalse(vm.authorizationIsCurrent(requests.single()))
    }

    @Test fun aRestrictedChatPreservesTheDraftAndExplainsTheRestriction() = runTest {
        val gateway = FakeGateway().apply { sendError = ChatPostingRestrictedException("Subscribers-only mode") }
        val vm = model(gateway)
        vm.open("chat")
        advanceUntilIdle()
        vm.onAction(LiveChatAction.DraftChanged("keep this"))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals("Subscribers-only mode", vm.uiState.value.postingRestriction)
        assertEquals("keep this", vm.uiState.value.draft)
        assertEquals(AppNotice.Message("Subscribers-only mode"), vm.actionNotices.first())
        gateway.sendError = null
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertNull(vm.uiState.value.postingRestriction)
        assertEquals("", vm.uiState.value.draft)
        vm.close()
    }

    @Test fun aReadTimeRestrictionOverridesBothAddressesUntilTheServerRemovesIt() = runTest {
        val gateway = FakeGateway().apply {
            pages += page(message("a")).copy(sendParams = "server-address", postingRestriction = "Subscribers-only mode")
        }
        val vm = model(gateway)
        vm.open("chat", "broadcast-address")
        advanceUntilIdle()
        assertFalse(vm.uiState.value.canSend)
        assertEquals("Subscribers-only mode", vm.uiState.value.postingRestriction)
        vm.onAction(LiveChatAction.DraftChanged("keep this"))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals("keep this", vm.uiState.value.draft)
        assertTrue(gateway.sent.isEmpty())

        gateway.receive!!(page(message("b")))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.canSend)
        assertNull(vm.uiState.value.postingRestriction)
        assertTrue("A permission update must not submit a draft", gateway.sent.isEmpty())
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf("broadcast-address" to "keep this"), gateway.sent)
        assertEquals("", vm.uiState.value.draft)
        vm.close()
    }

    @Test fun aSlowReopenKeepsMessagesAndWaitsForCurrentPostingEvidence() = runTest {
        val gateway = FakeGateway().apply { pages += page(message("a")) }
        val vm = model(gateway)
        vm.open("chat", "broadcast-address")
        advanceUntilIdle()
        vm.onAction(LiveChatAction.DraftChanged("keep this"))
        val gate = CompletableDeferred<Unit>()
        gateway.readGate = gate
        gateway.pages += page(message("b")).copy(postingRestriction = "Subscribers-only mode")
        vm.close()
        vm.open("chat", "broadcast-address")
        assertTrue("Reopening must synchronously distinguish connecting from read-only", vm.uiState.value.connecting)
        advanceUntilIdle()
        assertEquals(listOf("a"), (vm.uiState.value.content as LiveChatContent.Ready).messages.map { it.id })
        assertFalse(vm.uiState.value.canSend)
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertTrue(gateway.sent.isEmpty())
        assertEquals("keep this", vm.uiState.value.draft)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.connecting)
        assertFalse(vm.uiState.value.canSend)
        assertEquals("Subscribers-only mode", vm.uiState.value.postingRestriction)
        assertEquals(listOf("a", "b"), (vm.uiState.value.content as LiveChatContent.Ready).messages.map { it.id })
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertTrue(gateway.sent.isEmpty())

        gateway.receive!!(page(message("c")))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.canSend)
        assertTrue("A permission change must not resubmit the draft", gateway.sent.isEmpty())
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf("broadcast-address" to "keep this"), gateway.sent)
        vm.close()
    }

    @Test fun reopeningCannotReuseAnOldAddressOrAnOldReadCallback() = runTest {
        val gateway = FakeGateway().apply {
            initialSendParams = "old-address"
            pages += page(message("a"))
        }
        val vm = model(gateway)
        vm.open("chat")
        advanceUntilIdle()
        val previousRead = gateway.receive!!
        vm.onAction(LiveChatAction.DraftChanged("keep this"))
        vm.close()
        val gate = CompletableDeferred<Unit>()
        gateway.readGate = gate
        gateway.initialSendParams = null
        vm.open("chat")
        advanceUntilIdle()
        previousRead(page(message("stale")).copy(sendParams = "stale-address"))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.connecting)
        assertFalse(vm.uiState.value.canSend)
        assertEquals(listOf("a"), (vm.uiState.value.content as LiveChatContent.Ready).messages.map { it.id })
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertTrue(gateway.sent.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.connecting)
        assertFalse("An address from the previous connection must remain invalid", vm.uiState.value.canSend)
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertTrue(gateway.sent.isEmpty())
        gateway.receive!!(page(message("b")).copy(sendParams = "new-address"))
        advanceUntilIdle()
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf("new-address" to "keep this"), gateway.sent)
        vm.close()
    }

    @Test fun aFailedReconnectStopsConnectingAndRetryRestoresTheRetainedMessages() = runTest {
        val gateway = FakeGateway().apply { pages += page(message("a")) }
        val vm = model(gateway)
        vm.open("chat")
        advanceUntilIdle()
        vm.close()
        val gate = CompletableDeferred<Unit>()
        gateway.readGate = gate
        gateway.listenError = RuntimeException("offline")
        vm.open("chat")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.connecting)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(LiveChatContent.Failed, vm.uiState.value.content)
        assertFalse(vm.uiState.value.connecting)
        assertFalse(vm.uiState.value.canSend)

        gateway.listenError = null
        gateway.readGate = null
        vm.onAction(LiveChatAction.Retry)
        assertTrue(vm.uiState.value.connecting)
        advanceUntilIdle()
        assertEquals(listOf("a"), (vm.uiState.value.content as LiveChatContent.Ready).messages.map { it.id })
        assertFalse(vm.uiState.value.connecting)
        assertTrue(vm.uiState.value.canSend)
        assertTrue(gateway.sent.isEmpty())
        vm.close()
    }

    @Test fun serverReplayDisablesPostingEvenBeforeWatchMetadataCatchesUp() = runTest {
        val gateway = FakeGateway()
        val vm = model(gateway)
        vm.open("chat", "broadcast-address")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.canSend)
        vm.onAction(LiveChatAction.DraftChanged("keep this"))
        gateway.receive!!(page(message("replay")).copy(replay = true, sendParams = "old-live-address"))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.replay)
        assertFalse(vm.uiState.value.canSend)
        gateway.receive!!(page(message("late")).copy(sendParams = "old-live-address"))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.replay)
        assertFalse(vm.uiState.value.canSend)
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertTrue(gateway.sent.isEmpty())
        assertEquals("keep this", vm.uiState.value.draft)
        vm.close()
    }

    @Test fun messagesAreCappedAtTheWindow() = runTest {
        val gateway = FakeGateway()
        gateway.pages += page(*Array(300) { message("m$it") })
        val vm = model(gateway)
        vm.open("key")
        advanceUntilIdle()
        val content = vm.uiState.value.content as LiveChatContent.Ready
        assertEquals(LiveChatViewModel.MAX_MESSAGES, content.messages.size)
        assertEquals("m100", content.messages.first().id)
        vm.close()
    }

    @Test fun fixtureGatewayRendersAnEmptyReadyState() = runTest {
        val vm = model(null)
        vm.open("key")
        advanceUntilIdle()
        assertEquals(LiveChatContent.Ready(emptyList()), vm.uiState.value.content)
        assertTrue(vm.uiState.value.signedIn)
    }

    @Test fun signingInRefreshesTheComposerWithoutRecreatingTheWatchPage() = runTest {
        val gateway = FakeGateway()
        val vm = model(gateway, signedIn = false)
        vm.open("key")
        advanceUntilIdle()
        vm.updateSession(true, 2)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.signedIn)
        vm.onAction(LiveChatAction.DraftChanged("hello"))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf("send-params" to "hello"), gateway.sent)
        vm.close()
    }

    @Test fun aCompletedSendDoesNotEraseTextTypedWhileWaiting() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gateway = FakeGateway().apply { sendGate = gate }
        val vm = model(gateway)
        vm.open("key")
        advanceUntilIdle()
        vm.onAction(LiveChatAction.DraftChanged("first"))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        vm.onAction(LiveChatAction.DraftChanged("next draft"))
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("next draft", vm.uiState.value.draft)
        vm.close()
    }

    @Test fun anotherStreamCancelsTheOldSendAndClearsItsDraft() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gateway = FakeGateway().apply { sendGate = gate }
        val vm = model(gateway)
        vm.open("first")
        advanceUntilIdle()
        vm.onAction(LiveChatAction.DraftChanged("old draft"))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        vm.open("second")
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(gateway.sent.isEmpty())
        assertEquals("", vm.uiState.value.draft)
        assertFalse(vm.uiState.value.sending)
        vm.close()
    }

    @Test fun moderationActionsApplyInOrderIncludingAuthorWideRemovals() = runTest {
        val gateway = FakeGateway()
        val first = message("first").copy(authorId = "channel")
        val removed = message("removed")
        gateway.pages += page(first)
        gateway.pages += ChatPage(listOf(removed), listOf(ChatRemoval("removed", null), ChatRemoval(null, "channel")),
            null, 1000, listOf(ChatAction.Add(removed), ChatAction.Remove(ChatRemoval("removed", null)),
                ChatAction.Remove(ChatRemoval(null, "channel"))))
        val vm = model(gateway)
        vm.open("key")
        advanceUntilIdle()
        assertTrue((vm.uiState.value.content as LiveChatContent.Ready).messages.isEmpty())
        vm.close()
    }

    @Test fun aChatWithoutASendEndpointStaysReadOnly() = runTest {
        val vm = model(object : LiveChatGateway {
            override suspend fun listen(key: String, onPage: (ChatPage) -> Unit) {
                onPage(page(message("one")))
                awaitCancellation()
            }
            override suspend fun send(continuation: String, key: String, text: String) { fail("No send params were provided") }
        })
        vm.open("key")
        advanceUntilIdle()
        assertFalse(vm.uiState.value.canSend)
        vm.onAction(LiveChatAction.DraftChanged("hello"))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        vm.close()
    }

    @Test fun tvPollingUsesTheKnownBroadcastAddressAndPreservesPhotos() = runTest {
        val gateway = FakeGateway().apply {
            initialSendParams = null
            pages += page(message("one").copy(photo = "https://yt4.ggpht.com/avatar=s64"))
        }
        val vm = model(gateway)
        vm.open("continuation", "broadcast-address")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.canSend)
        assertEquals("https://yt4.ggpht.com/avatar=s64",
            (vm.uiState.value.content as LiveChatContent.Ready).messages.single().photo)
        vm.updateSession(true, 2)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.canSend)
        vm.onAction(LiveChatAction.DraftChanged("hello"))
        vm.onAction(LiveChatAction.Send)
        advanceUntilIdle()
        assertEquals(listOf("broadcast-address" to "hello"), gateway.sent)
        assertEquals("", vm.uiState.value.draft)
        vm.close()
    }

    @Test fun endedPollingCannotReenablePostingWithBroadcastParams() = runTest {
        val vm = model(EndingGateway(listOf(page(message("one")))))
        vm.open("continuation", "broadcast-address")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.ended)
        assertFalse(vm.uiState.value.canSend)
        vm.close()
    }

    /** A gateway whose continuation ends normally, as the server does when a stream ends. */
    private class EndingGateway(private val pages: List<ChatPage>) : LiveChatGateway {
        var replayCalls = 0
        var replayPosition = -1L
        override suspend fun listen(key: String, onPage: (ChatPage) -> Unit) {
            pages.forEach(onPage)
        }
        override suspend fun replay(key: String, positionMs: () -> Long, onPage: (ChatPage) -> Unit) {
            replayCalls++
            replayPosition = positionMs()
            pages.forEach(onPage)
        }
        override suspend fun send(continuation: String, key: String, text: String) = Unit
    }

    @Test fun aFinishedLiveStreamKeepsItsTranscriptAndStopsPosting() = runTest {
        val gateway = EndingGateway(listOf(page(message("a"))))
        val vm = model(gateway, signedIn = true)
        vm.open("key")
        advanceUntilIdle()
        val state = vm.uiState.value
        assertEquals(listOf("a"), (state.content as LiveChatContent.Ready).messages.map { it.id })
        assertTrue("A completed continuation means the stream ended", state.ended)
        assertFalse(state.replay)
        assertFalse("Ended chat cannot post", state.canSend)
        vm.close()
    }

    @Test fun anEndedStreamReplaysAtThePlayerPosition() = runTest {
        val gateway = EndingGateway(listOf(page(message("a"), message("b"))))
        val position = 65_000L
        val vm = model(gateway, signedIn = true)
        vm.openReplay("key") { position }
        advanceUntilIdle()
        val state = vm.uiState.value
        assertTrue(state.replay)
        assertTrue(state.ended)
        assertFalse(state.canSend)
        assertEquals(65_000L, gateway.replayPosition)
        assertEquals(setOf("a", "b"), (state.content as LiveChatContent.Ready).messages.map { it.id }.toSet())
        vm.close()
    }

    @Test fun aLiveStreamThatEndsSwitchesToReplayWithoutDroppingMessages() = runTest {
        val gateway = object : LiveChatGateway {
            var replayPosition = -1L
            override suspend fun listen(key: String, onPage: (ChatPage) -> Unit) {
                onPage(page(message("live")))
                awaitCancellation()
            }
            override suspend fun replay(key: String, positionMs: () -> Long, onPage: (ChatPage) -> Unit) {
                replayPosition = positionMs()
                onPage(page(message("replay")))
            }
            override suspend fun send(continuation: String, key: String, text: String) = Unit
        }
        val vm = model(gateway, signedIn = true)
        vm.open("key", "broadcast-address")
        advanceUntilIdle()
        assertFalse(vm.uiState.value.ended)
        vm.openReplay("key") { 12_000L }
        advanceUntilIdle()
        val state = vm.uiState.value
        assertTrue(state.replay)
        assertTrue(state.ended)
        assertEquals(listOf("live", "replay"), (state.content as LiveChatContent.Ready).messages.map { it.id })
        assertEquals(12_000L, gateway.replayPosition)
        vm.close()
    }
}
