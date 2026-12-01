package com.hhst.youtubelite.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hhst.youtubelite.content.KeywordFilters
import com.liskovsoft.youtubeapi.videoinfo.V2.Notice
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticeDestination
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotificationsUiState(
    val signedIn: Boolean,
    val generation: Long,
    val notices: List<Notice> = emptyList(),
    val nextKey: String? = null,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
    val pending: Set<Notice> = emptySet(),
    val failedAction: Notice? = null,
    val failedHide: Boolean = false,
)

class NotificationsViewModel(
    private val repository: NotificationsRepository,
    signedIn: Boolean,
    generation: Long,
) : ViewModel() {
    private val state = MutableStateFlow(NotificationsUiState(signedIn, generation))
    val uiState = state.asStateFlow()
    data class Destination(val target: NoticeDestination, val generation: Long)
    private val navigation = Channel<Destination>(Channel.BUFFERED)
    val destinations = navigation.receiveAsFlow()
    private var readJob: Job? = null
    private var nextJob: Job? = null
    private val writes = mutableMapOf<Notice, Job>()
    private val continuations = mutableSetOf<String>()
    private val readNotices = mutableSetOf<Any>()
    private val hiddenNotices = mutableSetOf<Any>()
    private var sourceNotices = emptyList<Notice>()
    private var lastLoadedAtMs = 0L

    init {
        viewModelScope.launch {
            KeywordFilters.state.collect {
                writes.filterKeys(::blocked).values.forEach(Job::cancel)
                state.update { current -> current.copy(notices = applyConfirmed(sourceNotices),
                    pending = current.pending.filterNot(::blocked).toSet(),
                    failedAction = current.failedAction?.takeUnless(::blocked)) }
            }
        }
        refresh()
    }

    fun updateSession(signedIn: Boolean, generation: Long) {
        if (state.value.signedIn == signedIn && state.value.generation == generation) return
        readJob?.cancel()
        readJob = null
        nextJob?.cancel()
        nextJob = null
        writes.values.forEach { it.cancel() }
        writes.clear()
        continuations.clear()
        readNotices.clear()
        hiddenNotices.clear()
        sourceNotices = emptyList()
        lastLoadedAtMs = 0L
        state.value = NotificationsUiState(signedIn, generation, loading = signedIn)
        refresh()
    }

    fun refreshIfStale(nowMs: Long = System.currentTimeMillis()) {
        val current = state.value
        if (current.signedIn && current.loaded && !current.loading &&
            lastLoadedAtMs > 0 && nowMs - lastLoadedAtMs >= 5 * 60 * 1000L) {
            refresh()
        }
    }

    fun refresh() {
        val current = state.value
        if (!current.signedIn || readJob?.isActive == true) return
        nextJob?.cancel()
        state.update { it.copy(loading = true, failed = false, loadingMore = false, moreFailed = false) }
        readJob = viewModelScope.launch {
            try {
                val page = repository.page(current.generation)
                currentCoroutineContext().ensureActive()
                if (state.value.generation != current.generation) return@launch
                continuations.clear()
                sourceNotices = mergeNotices(emptyList(), page.notices)
                lastLoadedAtMs = System.currentTimeMillis()
                state.update { it.copy(notices = applyConfirmed(sourceNotices), nextKey = page.nextKey, loading = false, loaded = true) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (state.value.generation == current.generation) state.update {
                    it.copy(loading = false, failed = !error.isSessionCancellation())
                }
            }
        }
    }

    fun next() {
        val current = state.value
        val cursor = current.nextKey ?: return
        if (!current.signedIn || current.loading || nextJob?.isActive == true || cursor in continuations) return
        state.update { it.copy(loadingMore = true, moreFailed = false) }
        nextJob = viewModelScope.launch {
            try {
                val page = repository.page(current.generation, cursor)
                currentCoroutineContext().ensureActive()
                if (state.value.generation != current.generation) return@launch
                continuations += cursor
                sourceNotices = mergeNotices(sourceNotices, page.notices)
                state.update { state ->
                    state.copy(notices = applyConfirmed(sourceNotices),
                        nextKey = page.nextKey?.takeUnless { it in continuations }, loadingMore = false)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (state.value.generation == current.generation) state.update {
                    it.copy(loadingMore = false, moreFailed = !error.isSessionCancellation())
                }
            }
        }
    }

    fun open(notice: Notice) {
        if (blocked(notice) || state.value.notices.none { it === notice }) return
        notice.destination?.let { navigation.trySend(Destination(it, state.value.generation)) }
        if (notice.read != true && notice.readCommand != null) markRead(notice)
    }

    fun markRead(notice: Notice) = write(notice, hide = false)
    fun hide(notice: Notice) = write(notice, hide = true)
    fun retryAction() {
        val current = state.value
        current.failedAction?.let { write(it, current.failedHide) }
    }

    private fun write(notice: Notice, hide: Boolean) {
        val current = state.value
        if (blocked(notice) || !current.signedIn || current.notices.none { identity(it) == identity(notice) } ||
            (current.notices.none { it === notice } && current.failedAction !== notice) ||
            writes.any { identity(it.key) == identity(notice) && it.value.isActive } ||
            (if (hide) notice.hideKey.isNullOrBlank() else notice.readCommand == null || notice.read == true)) return
        state.update { it.copy(pending = it.pending + notice, failedAction = null) }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (hide) repository.hide(notice, current.generation) else repository.markRead(notice, current.generation)
                if (state.value.generation != current.generation) return@launch
                if (hide) hiddenNotices += identity(notice) else readNotices += identity(notice)
                state.update { it.copy(notices = applyConfirmed(it.notices)) }
            } catch (error: Exception) {
                if (state.value.generation == current.generation && !error.isSessionCancellation()) state.update {
                    it.copy(failedAction = notice, failedHide = hide)
                }
                if (error is CancellationException) throw error
            } finally {
                if (state.value.generation == current.generation) {
                    writes.remove(notice)
                    state.update { it.copy(pending = it.pending - notice) }
                }
            }
        }
        writes[notice] = job
        job.start()
    }

    private fun identity(notice: Notice): Any = notificationIdentity(notice)

    private fun mergeNotices(previous: List<Notice>, incoming: List<Notice>): List<Notice> {
        val merged = LinkedHashMap<Any, Notice>()
        previous.forEach { merged[identity(it)] = it }
        incoming.forEach { merged[identity(it)] = it }
        return merged.values.toList()
    }

    private fun applyConfirmed(notices: List<Notice>) = notices.distinctBy(::identity)
        .filterNot { identity(it) in hiddenNotices || blocked(it) }
        .map { if (identity(it) in readNotices) it.copy(read = true) else it }

    private fun blocked(notice: Notice) = KeywordFilters.blocks(notice.title, notice.message, notice.author)

    private fun Exception.isSessionCancellation() = this is CancellationException ||
        (this as? RequestException)?.failure?.code == "session_changed"
}
