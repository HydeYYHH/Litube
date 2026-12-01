package com.hhst.youtubelite.watch.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.MediaException
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.requireConfirmation
import com.hhst.youtubelite.data.media.requireValue
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.diagnostics.writeFailureNotice
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.ChatAction
import com.liskovsoft.youtubeapi.videoinfo.V2.ChatPage
import com.liskovsoft.youtubeapi.videoinfo.V2.ChatPoller
import com.liskovsoft.youtubeapi.videoinfo.V2.ChatReplay
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Chat transport; the fixture seam passes null and renders a static empty state. */
interface LiveChatGateway {
    /** Polls chat pages, releasing the MediaClient worker between requests. */
    suspend fun listen(key: String, onPage: (ChatPage) -> Unit)
    /** Defaults to the live loop so a seam that only models live chat stays valid. */
    suspend fun replay(key: String, positionMs: () -> Long, onPage: (ChatPage) -> Unit) = listen(key, onPage)
    suspend fun replay(key: String, positionMs: () -> Long, onPage: (ChatPage) -> Unit, onReset: () -> Unit) =
        replay(key, positionMs, onPage)
    suspend fun send(continuation: String, key: String, text: String)
}

class ChatPostingRestrictedException(val reason: String) : Exception("chat_posting_restricted")
class ChatAuthorizationRequiredException : Exception("chat_authorization_required")

class MediaLiveChatGateway(
    private val client: MediaClient,
    private val session: () -> AccountSession = { MediaSession.coreSession() },
) : LiveChatGateway {
    private val livePollers = ConcurrentHashMap<String, ChatPoller>()

    override suspend fun listen(key: String, onPage: (ChatPage) -> Unit) {
        var poller: ChatPoller? = null
        try {
            while (true) {
                val page = client.read { _, http ->
                    val current = poller ?: ChatPoller(key, session()).also {
                        poller = it
                        livePollers.put(key, it)?.close()
                    }
                    current.read(http).requireValue()
                }
                onPage(page)
                if (page.nextKey == null) break
                delay(page.waitMs)
            }
        } finally {
            poller?.let {
                livePollers.remove(key, it)
                it.close()
            }
        }
    }

    override suspend fun replay(key: String, positionMs: () -> Long, onPage: (ChatPage) -> Unit) {
        replay(key, positionMs, onPage, onReset = {})
    }

    override suspend fun replay(key: String, positionMs: () -> Long, onPage: (ChatPage) -> Unit, onReset: () -> Unit) {
        var replay: ChatReplay? = null
        var previousPosition: Long? = null
        try {
            while (true) {
                val position = positionMs()
                val page = client.read { _, http ->
                    val current = replay ?: ChatReplay(key, session()).also { replay = it }
                    current.read(position, http).requireValue()
                }
                if (previousPosition == null || position < previousPosition) onReset()
                onPage(page)
                previousPosition = position
                if (page.nextKey == null) break
                delay(REPLAY_POLL_MS)
            }
        } finally {
            replay?.close()
        }
    }

    override suspend fun send(continuation: String, key: String, text: String) {
        try {
            client.write(invalidateKeys = null) { context, http ->
                if (!context.signedIn) throw SignInRequiredException()
                val poller = livePollers[continuation] ?: throw UnconfirmedActionException()
                poller.sender(key).requireValue().send(text, http).requireValue().requireConfirmation()
            }
        } catch (error: MediaException) {
            if (error.failure.code == "session_changed") throw CancellationException("Session changed")
            if (error.failure.kind == RequestFailure.AUTH) {
                throw ChatAuthorizationRequiredException()
            }
            if (error.failure.code == "chat_posting_restricted")
                throw ChatPostingRestrictedException(error.failure.detail ?: "Chat posting is restricted")
            throw error
        }
    }

    private companion object {
        const val REPLAY_POLL_MS = 2_000L
    }
}

class LiveChatViewModel(
    private val gateway: LiveChatGateway?,
    signedIn: Boolean = true,
) : ViewModel() {
    private val _uiState = MutableStateFlow(LiveChatUiState(signedIn = gateway == null || signedIn, canSend = gateway == null))
    val uiState: StateFlow<LiveChatUiState> = _uiState.asStateFlow()
    private val notices = Channel<AppNotice>(Channel.BUFFERED)
    val actionNotices = notices.receiveAsFlow()
    private val authorizations = Channel<Long>(Channel.BUFFERED)
    val authorizationRequests = authorizations.receiveAsFlow()
    fun authorizationIsCurrent(request: Long): Boolean = request == epoch && key != null && !replay && _uiState.value.signedIn

    private var key: String? = null
    private var listenJob: Job? = null
    private var sendJob: Job? = null
    private var displayedKey: String? = null
    private var generation: Long? = null
    private var epoch = 0L
    private var sendParams: String? = null
    private var messageParams: String? = null
    private var displayedMessageParams: String? = null
    private var replay = false
    private var displayedReplay = false
    private var position: () -> Long = { 0L }
    private val transcript = linkedMapOf<String, LiveChatMessage>()
    private var lastReadiness: Map<String, Any?>? = null

    init {
        viewModelScope.launch {
            KeywordFilters.state.collect {
                _uiState.update { state ->
                    if (state.content is LiveChatContent.Ready) state.copy(content = LiveChatContent.Ready(visibleMessages())) else state
                }
            }
        }
    }

    private fun visibleMessages() = transcript.values.filterNot { KeywordFilters.blocks(it.author, it.text) }

    fun updateSession(signedIn: Boolean, generation: Long) {
        if (this.generation == generation && _uiState.value.signedIn == signedIn) return
        val reopen = key
        val reopenReplay = replay
        val reopenPosition = position
        val reopenParams = messageParams
        close()
        this.generation = generation
        displayedKey = null
        transcript.clear()
        sendParams = null
        _uiState.value = LiveChatUiState(signedIn = signedIn, canSend = gateway == null)
        reopen?.let { open(it, reopenReplay, reopenPosition, reopenParams) }
    }

    /** Opens the stream for a chat continuation key; repeated opens with the same key are free. */
    fun open(key: String, messageParams: String? = null) = open(key, replay = false, position = { 0L }, messageParams = messageParams)

    /** Follows an ended stream's replay at the player position; posting is disabled because the stream is over. */
    fun openReplay(key: String, position: () -> Long) = open(key, replay = true, position = position, messageParams = null)

    private fun open(key: String, replay: Boolean, position: () -> Long, messageParams: String?) {
        if (this.key == key && this.replay == replay && this.messageParams == messageParams && listenJob?.isActive == true) return
        close()
        this.key = key
        this.replay = replay
        this.position = position
        this.messageParams = messageParams
        if (displayedKey != key || (displayedReplay == replay && displayedMessageParams != messageParams)) {
            transcript.clear()
            displayedKey = key
            displayedMessageParams = messageParams
            displayedReplay = replay
            sendParams = null
            _uiState.update {
                LiveChatUiState(signedIn = it.signedIn, canSend = gateway == null, replay = replay)
            }
        } else if (displayedReplay != replay) {
            // Same chat, live ended and the replay took over: keep the transcript.
            displayedReplay = replay
            displayedMessageParams = messageParams
            sendParams = null
            _uiState.update { it.copy(replay = replay, ended = false, canSend = false) }
        }
        val current = epoch
        val gateway = gateway ?: run {
            _uiState.update { it.copy(content = LiveChatContent.Ready(emptyList())) }
            return
        }
        _uiState.update { state ->
            state.copy(
                content = if (state.content is LiveChatContent.Ready) state.content else LiveChatContent.Loading,
                ended = false, replay = replay, canSend = false, connecting = true, postingRestriction = null,
            )
        }
        listenJob = viewModelScope.launch {
            try {
                if (replay) {
                    var reset = false
                    gateway.replay(key, position, onPage = { page ->
                        val clear = reset
                        reset = false
                        viewModelScope.launch { if (current == epoch) apply(page, reset = clear) }
                    }, onReset = { reset = true })
                } else {
                    gateway.listen(key) { page ->
                        viewModelScope.launch { if (current == epoch) apply(page) }
                    }
                }
                if (current == epoch) {
                    // The continuation stopped: the stream or its replay is over.
                    _uiState.update { state ->
                        state.copy(
                            content = if (state.content == LiveChatContent.Loading) LiveChatContent.Ready(emptyList()) else state.content,
                            ended = true, sending = false, canSend = false, connecting = false,
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (current == epoch) _uiState.update {
                    it.copy(content = LiveChatContent.Failed, canSend = false, connecting = false)
                }
            }
        }
    }

    fun close() {
        epoch++
        lastReadiness = null
        listenJob?.cancel()
        sendJob?.cancel()
        sendJob = null
        _uiState.update { it.copy(sending = false, canSend = gateway == null, connecting = false) }
        listenJob = null
        key = null
        sendParams = null
        messageParams = null
        replay = false
        position = { 0L }
    }

    fun onAction(action: LiveChatAction) {
        when (action) {
            is LiveChatAction.DraftChanged ->
                _uiState.update { it.copy(draft = action.text.take(MAX_MESSAGE_LENGTH + 1)) }
            LiveChatAction.Send -> send()
            LiveChatAction.Retry -> key?.let { open(it, replay, position, messageParams) }
            LiveChatAction.SignIn -> notices.trySend(AppNotice.SignIn)
        }
    }

    private fun apply(page: ChatPage, reset: Boolean = false) {
        // An active stream can become a replay while its watch metadata is still live.
        if (page.replay) replay = true
        if (!replay) (page.sendParams?.takeIf { it.isNotBlank() } ?: messageParams)?.let { sendParams = it }
        _uiState.update { state ->
            if (reset) transcript.clear()
            val messages = transcript
            val actions = page.actions.ifEmpty {
                page.messages.map { ChatAction.Add(it) } +
                    page.removals.map { ChatAction.Remove(it) }
            }
            for (action in actions) {
                when (action) {
                    is ChatAction.Add -> {
                        val message = action.message
                        val id = message.id ?: continue
                        val text = message.text?.takeIf { it.isNotBlank() } ?: continue
                        if (id !in messages) messages[id] = LiveChatMessage(id, message.author.orEmpty(),
                            text, message.photo.orEmpty(), message.authorId)
                    }
                    is ChatAction.Remove -> {
                        action.removal.messageId?.let(messages::remove)
                        action.removal.authorId?.let { author -> messages.entries.removeAll { it.value.authorId == author } }
                    }
                }
            }
            while (transcript.size > MAX_MESSAGES) transcript.remove(transcript.keys.first())
            state.copy(content = LiveChatContent.Ready(visibleMessages()),
                canSend = sendParams != null && page.postingRestriction.isNullOrBlank() && !replay && !state.ended,
                postingRestriction = page.postingRestriction, replay = replay, connecting = false)
        }
        val state = _uiState.value
        val readiness = mapOf(
            "reason" to when {
                !state.signedIn -> "signed_out"
                state.replay || page.replay -> "replay"
                state.ended -> "ended"
                !page.postingRestriction.isNullOrBlank() -> "server_restriction"
                sendParams == null -> "missing_broadcast_address"
                state.canSend -> "ready"
                else -> "unavailable"
            },
            "signed_in" to state.signedIn,
            "can_send" to state.canSend,
            "page_address_present" to !page.sendParams.isNullOrBlank(),
            "broadcast_address_present" to !messageParams.isNullOrBlank(),
            "retained_address_present" to (sendParams != null),
            "server_restricted" to !page.postingRestriction.isNullOrBlank(),
            "replay" to (state.replay || page.replay),
            "ended" to state.ended,
        )
        if (readiness != lastReadiness) {
            lastReadiness = readiness
            AppLog.event(AppLog.Category.NETWORK, "live_chat_readiness", readiness)
        }
    }

    private fun send() {
        val state = _uiState.value
        val text = state.draft.trim()
        if (text.isEmpty() || state.sending || state.ended || state.replay) return
        val continuation = key ?: return
        if (!state.signedIn) {
            notices.trySend(AppNotice.SignIn)
            return
        }
        if (!state.canSend || state.connecting) return
        val params = sendParams ?: return
        if (text.length > MAX_MESSAGE_LENGTH) {
            notices.trySend(AppNotice.LocalizedMessage(R.string.chat_message_character_limit, listOf(MAX_MESSAGE_LENGTH)))
            return
        }
        val gateway = gateway ?: return
        val current = epoch
        _uiState.update { it.copy(sending = true) }
        sendJob = viewModelScope.launch {
            try {
                gateway.send(continuation, params, text)
                if (current == epoch) _uiState.update {
                    it.copy(sending = false, draft = if (it.draft == state.draft) "" else it.draft, postingRestriction = null)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: ChatPostingRestrictedException) {
                if (current == epoch) {
                    _uiState.update { it.copy(sending = false, postingRestriction = error.reason) }
                    notices.trySend(AppNotice.Message(error.reason))
                }
            } catch (error: ChatAuthorizationRequiredException) {
                if (current == epoch) {
                    _uiState.update { it.copy(sending = false) }
                    authorizations.trySend(current)
                }
            } catch (error: SignInRequiredException) {
                if (current == epoch) {
                    _uiState.update { it.copy(sending = false, signedIn = false) }
                    notices.trySend(AppNotice.SignIn)
                }
            } catch (error: Exception) {
                if (current == epoch) {
                    _uiState.update { it.copy(sending = false) }
                    notices.trySend(writeFailureNotice(
                        "send_live_chat", error, message = when ((error as? MediaException)?.failure?.code) {
                            "chat_posting_restricted" -> "This stream does not allow this message. Check its chat restrictions."
                            "chat_rate_limited" -> "YouTube is limiting messages. Wait before sending again."
                            "chat_message_rejected" -> (error as MediaException).failure.detail ?: "YouTube could not send this message. Your draft has been kept."
                            else -> "Couldn't confirm that your message was sent. Your draft has been kept."
                        }))
                }
            }
        }
    }

    override fun onCleared() = close()

    companion object {
        const val MAX_MESSAGES = 200
        const val MAX_MESSAGE_LENGTH = 200
    }
}
