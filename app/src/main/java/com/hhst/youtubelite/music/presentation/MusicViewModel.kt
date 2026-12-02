package com.hhst.youtubelite.music.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.core.ContentSnapshots
import com.hhst.youtubelite.core.PageSnapshotIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MusicTab(val browseId: String) {
    Home("FEmusic_home"), Explore("FEmusic_explore"), Library("FEmusic_library_landing")
}

data class MusicState(val tab: MusicTab = MusicTab.Home, val request: MusicRequest = MusicRequest(),
    val page: MusicPage? = null, val loading: Boolean = false, val failed: Boolean = false,
    val appending: Boolean = false, val appendFailed: Boolean = false, val commandPending: Boolean = false,
    val depth: Int = 0, val appendingPage: Boolean = false, val pageAppendFailed: Boolean = false,
    val appendingSections: Set<Int> = emptySet(), val failedSections: Set<Int> = emptySet(),
    val filterId: String? = null, val pendingCommandKey: String? = null, val playbackPending: Boolean = false,
    val navigationFilters: List<MusicCommand> = emptyList()) {
    val isRootTab: Boolean
        get() = depth == 0 && request.params == null && MusicTab.entries.any { it.browseId == request.browseId }
}

class MusicViewModel(
    private val repository: MusicRepository,
    private val saved: SavedStateHandle,
    initialRequest: MusicRequest? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val snapshots: ContentSnapshots? = null,
    private val snapshotIdentity: () -> PageSnapshotIdentity? = { null },
    private val seedDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val hasSavedBrowse = saved.get<String>("music_browse") != null
    private val startRequest = if (!hasSavedBrowse && initialRequest != null) {
        initialRequest
    } else {
        MusicRequest(saved["music_browse"] ?: "FEmusic_home", saved["music_params"])
    }
    private val initialTab = MusicTab.entries.firstOrNull { it.name == saved.get<String>("music_tab") }
        ?: MusicTab.entries.firstOrNull { it.browseId == startRequest.browseId && startRequest.params == null }
        ?: MusicTab.Home
    private val _state = MutableStateFlow(MusicState(
        tab = initialTab,
        request = startRequest,
        filterId = if (!hasSavedBrowse && initialRequest != null) null else saved["music_filter"]))
    val state = _state.asStateFlow()
    private val stack = ArrayDeque<MusicState>().apply {
        saved.get<ArrayList<String>>("music_stack_filters")?.chunked(3)?.filter { it.size == 3 }?.forEach { values ->
            addLast(MusicState(_state.value.tab, MusicRequest(values[0], values[1].ifEmpty { null }),
                depth = size, filterId = values[2].ifEmpty { null }))
        } ?: saved.get<ArrayList<String>>("music_stack")?.chunked(2)?.filter { it.size == 2 }?.forEach { values ->
            addLast(MusicState(_state.value.tab, MusicRequest(values[0], values[1].ifEmpty { null }), depth = size))
        }
    }
    private val tabs = mutableMapOf<MusicTab, MusicState>()
    private val tabLoadedAtMs = mutableMapOf<MusicTab, Long>()
    private var cachedFilters: List<MusicCommand> = emptyList()
    private var navigationFilters: List<MusicCommand> = emptyList()
    private var lastLoadedAtMs = 0L
    private var read: Job? = null
    private var snapshotJob: Job? = null
    private var pageMoreJob: Job? = null
    private val sectionMoreJobs = mutableMapOf<Int, Job>()
    private var write: Job? = null
    private var playback: Job? = null
    private var epoch = 0
    private var actionEpoch = 0
    private data class PreparedProgram(
        val page: MusicPage, val entries: List<MusicEntry>, val readEpoch: Int,
        val filterRevision: Long, val preparedAtMs: Long,
    )
    private var preparedProgram: PreparedProgram? = null

    init { _state.update { it.copy(depth = stack.size) }; refresh() }

    fun tab(tab: MusicTab) {
        if (tab == state.value.tab && stack.isEmpty()) return
        val currentRoot = (stack.firstOrNull() ?: state.value).resting()
        tabs[state.value.tab] = currentRoot
        if (currentRoot.page == null) tabLoadedAtMs.remove(state.value.tab)
        stack.clear()
        cancelReads()
        val cached = tabs[tab]?.takeIf { tabLoadedAtMs[tab]?.let { loadedAt -> now() - loadedAt < STALE_MS } == true }
        if (cached == null) {
            tabs.remove(tab)
            tabLoadedAtMs.remove(tab)
        }
        _state.value = (cached?.copy(depth = 0) ?: MusicState(tab, MusicRequest(tab.browseId)))
            .copy(navigationFilters = navigationFilters)
        cachedFilters = cached?.page?.filters.orEmpty()
        persist()
        if (state.value.page == null) refresh()
    }

    fun open(request: MusicRequest) {
        if (request == state.value.request) return
        stack.addLast(state.value.resting())
        cancelReads()
        cachedFilters = emptyList()
        _state.value = MusicState(state.value.tab, request, depth = stack.size, navigationFilters = navigationFilters)
        persist()
        refresh()
    }

    fun back(): Boolean {
        val previous = stack.removeLastOrNull() ?: return false
        cancelReads()
        cachedFilters = previous.page?.filters.orEmpty()
        _state.value = previous.resting().copy(navigationFilters = navigationFilters)
        persist()
        if (previous.page == null) refresh()
        return true
    }

    fun refresh() = refresh(reuseFilterHandle = true)

    private fun refresh(reuseFilterHandle: Boolean) {
        val current = state.value
        val filterId = current.filterId
        load {
            if (filterId == null) repository.page(current.request)
            else {
                val currentFilters = if (reuseFilterHandle) current.page?.filters.orEmpty().ifEmpty { cachedFilters }
                    else emptyList()
                val currentOption = currentFilters.firstOrNull { it.selectionId == filterId }
                val retained = currentOption?.let { option ->
                    try { selectedPage(option, currentFilters) }
                    catch (_: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        null
                    }
                }
                retained ?: repository.page(current.request).let { fresh ->
                    fresh.filters.firstOrNull { it.selectionId == filterId }?.let { selectedPage(it, fresh.filters) }
                        ?: fresh
                }
            }
        }
    }

    fun filter(key: String) {
        val current = state.value
        val switchHome = current.isRootTab && current.tab != MusicTab.Home &&
            navigationFilters.any { it.key == key || it.selectionId == key }
        val source = if (switchHome) tabs[MusicTab.Home] ?: MusicState(MusicTab.Home, MusicRequest(MusicTab.Home.browseId)) else current
        val filters = if (source.isRootTab && source.tab == MusicTab.Home) {
            navigationFilters.ifEmpty { source.page?.filters.orEmpty().ifEmpty { cachedFilters } }
        } else source.page?.filters.orEmpty().ifEmpty { cachedFilters }
        val option = filters.firstOrNull { it.key == key || it.selectionId == key } ?: MusicCommand("", key)
        cancelReads()
        if (switchHome) {
            tabs[current.tab] = current.resting()
            stack.clear()
            _state.value = source.resting().copy(filterId = option.selectionId, page = null, depth = 0, navigationFilters = navigationFilters)
        } else _state.update { it.copy(filterId = option.selectionId, page = null) }
        cachedFilters = filters
        persist()
        load { selectedPage(option, filters) }
    }

    fun clearFilter() {
        if (state.value.isRootTab && state.value.tab != MusicTab.Home) tab(MusicTab.Home)
        cancelReads()
        _state.update { it.copy(filterId = null, page = null) }
        persist()
        refresh()
    }

    private suspend fun selectedPage(option: MusicCommand, filters: List<MusicCommand>): MusicPage {
        val page = repository.filter(option.key)
        val latest = page.filters.associateBy { it.selectionId }
        val merged = filters.map { latest[it.selectionId] ?: it } + page.filters.filter { optionFromPage ->
            filters.none { it.selectionId == optionFromPage.selectionId }
        }
        val choices = merged.ifEmpty { listOf(option) }
        return page.copy(filters = choices.map { it.copy(selected = it.selectionId == option.selectionId) })
    }

    private fun load(fetch: suspend () -> MusicPage) {
        cancelReads(preserveActions = true)
        snapshotJob?.cancel()
        val owner = epoch
        val currentState = state.value
        val snapTab = currentState.tab.takeIf { currentState.isRootTab && currentState.filterId == null }
        val requestIdentity = if (snapTab != null) snapshotIdentity() else null
        val store = snapshots
        _state.update {
            it.copy(
                loading = true,
                failed = false,
                appending = false,
                appendFailed = false,
                appendingPage = false,
                pageAppendFailed = false,
                appendingSections = emptySet(),
                failedSections = emptySet(),
            )
        }
        if (currentState.page == null && snapTab != null && store != null && requestIdentity != null) {
            snapshotJob = viewModelScope.launch {
                val cached = withContext(seedDispatcher) {
                    store.read("music-tab", requestIdentity.owner, requestIdentity.query(snapTab.browseId), MusicTabSnapshot::class.java)
                }?.firstOrNull() ?: return@launch
                if (owner == epoch && _state.value.page == null && _state.value.tab == snapTab) {
                    val page = MusicPage(
                        title = cached.title,
                        subtitle = cached.subtitle,
                        sections = cached.sections.map { MusicSection(it.title, it.entries) },
                    )
                    _state.update { it.copy(page = page) }
                }
            }
        }
        read = viewModelScope.launch {
            try {
                val page = fetch()
                if (owner == epoch) {
                    snapshotJob?.cancel()
                    val loadedAt = now()
                    lastLoadedAtMs = loadedAt
                    if (page.filters.isNotEmpty()) cachedFilters = page.filters
                    _state.update { current ->
                        if (current.isRootTab) tabLoadedAtMs[current.tab] = loadedAt
                        if (current.isRootTab && current.tab == MusicTab.Home) {
                            navigationFilters = if (navigationFilters.isEmpty()) page.filters
                            else navigationFilters.map { original ->
                                page.filters.firstOrNull { it.selectionId == original.selectionId }?.copy(title = original.title) ?: original
                            }
                        }
                        current.copy(page = page, loading = false, failed = false, navigationFilters = navigationFilters,
                            filterId = current.filterId?.takeIf { filter -> page.filters.any { it.selectionId == filter && it.selected } })
                    }
                    persist()
                    if (snapTab != null && store != null && requestIdentity != null && page.sections.isNotEmpty()) withContext(seedDispatcher) {
                        val job = currentCoroutineContext()[Job]!!
                        val snap = MusicTabSnapshot(
                            title = page.title,
                            subtitle = page.subtitle,
                            sections = page.sections.take(10).map { s -> MusicSectionSnapshot(s.title, s.entries.take(20)) },
                        )
                        store.writeCurrent("music-tab", requestIdentity.owner, requestIdentity.query(snapTab.browseId),
                            listOf(snap), MusicTabSnapshot::class.java) {
                            job.isActive && owner == epoch && requestIdentity == snapshotIdentity()
                        }
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) currentCoroutineContext().ensureActive()
                if (owner == epoch) {
                    snapshotJob?.cancel()
                    _state.update { it.copy(loading = false, failed = it.page == null) }
                }
            }
        }
    }

    fun more(section: Int? = null) {
        if (state.value.loading) return
        val page = state.value.page ?: return
        val cursor = if (section == null) page.next else page.sections.getOrNull(section)?.next
        if (cursor == null) return
        if (section == null) {
            if (state.value.appendingPage) return
            val owner = epoch
            _state.update { it.copy(appendingPage = true, pageAppendFailed = false, appending = true, appendFailed = false) }
            pageMoreJob?.cancel()
            pageMoreJob = viewModelScope.launch {
                try {
                    val next = repository.next(cursor)
                    if (owner == epoch) _state.update { current ->
                        val old = current.page ?: return@update current
                        val merged = old.append(null, next)
                        current.copy(
                            page = merged,
                            appendingPage = false,
                            pageAppendFailed = false,
                            appending = current.appendingSections.isNotEmpty(),
                            appendFailed = current.failedSections.isNotEmpty(),
                        )
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) currentCoroutineContext().ensureActive()
                    if (owner == epoch) _state.update { current ->
                        current.copy(
                            appendingPage = false,
                            pageAppendFailed = true,
                            appending = current.appendingSections.isNotEmpty(),
                            appendFailed = true,
                        )
                    }
                }
            }
        } else {
            if (section in state.value.appendingSections) return
            val owner = epoch
            _state.update { current ->
                val sections = current.appendingSections + section
                current.copy(
                    appendingSections = sections,
                    failedSections = current.failedSections - section,
                    appending = true,
                    appendFailed = false,
                )
            }
            sectionMoreJobs.remove(section)?.cancel()
            sectionMoreJobs[section] = viewModelScope.launch {
                try {
                    val next = repository.next(cursor)
                    if (owner == epoch) _state.update { current ->
                        val old = current.page ?: return@update current
                        val merged = old.append(section, next)
                        val sections = current.appendingSections - section
                        val failed = current.failedSections - section
                        current.copy(
                            page = merged,
                            appendingSections = sections,
                            failedSections = failed,
                            appending = current.appendingPage || sections.isNotEmpty(),
                            appendFailed = current.pageAppendFailed || failed.isNotEmpty(),
                        )
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) currentCoroutineContext().ensureActive()
                    if (owner == epoch) _state.update { current ->
                        val sections = current.appendingSections - section
                        val failed = current.failedSections + section
                        current.copy(
                            appendingSections = sections,
                            failedSections = failed,
                            appending = current.appendingPage || sections.isNotEmpty(),
                            appendFailed = true,
                        )
                    }
                } finally {
                    if (owner == epoch && sectionMoreJobs[section] === currentCoroutineContext()[Job]) {
                        sectionMoreJobs.remove(section)
                    }
                }
            }
        }
    }

    fun command(command: MusicCommand, onFailure: (Exception) -> Unit) {
        if (state.value.commandPending || write?.isActive == true) return
        val owner = actionEpoch
        preparedProgram = null
        _state.update { it.copy(commandPending = true, pendingCommandKey = command.key) }
        write = viewModelScope.launch {
            try {
                repository.perform(command.key)
                if (owner == actionEpoch) { _state.update { it.copy(commandPending = false, pendingCommandKey = null) }; refresh() }
            } catch (error: Exception) {
                if (error is CancellationException) currentCoroutineContext().ensureActive()
                if (owner == actionEpoch) { _state.update { it.copy(commandPending = false, pendingCommandKey = null) }; onFailure(error) }
            }
        }
    }

    fun playAll(onReady: (List<MusicEntry>) -> Unit, onFailure: (Exception) -> Unit) {
        val page = state.value.page ?: return
        if (state.value.playbackPending || playback?.isActive == true) return
        val owner = actionEpoch
        val readOwner = epoch
        val filters = KeywordFilters.state.value.revision
        val prepared = preparedProgram?.takeIf {
            !state.value.commandPending && it.page === page && it.readEpoch == readOwner && it.filterRevision == filters &&
                now() - it.preparedAtMs in 0 until PROGRAM_REUSE_MS
        }
        _state.update { it.copy(playbackPending = true) }
        playback = viewModelScope.launch {
            try {
                if (prepared != null && preparedProgram === prepared && !state.value.commandPending &&
                    state.value.page === page && prepared.filterRevision == KeywordFilters.state.value.revision &&
                    now() - prepared.preparedAtMs in 0 until PROGRAM_REUSE_MS) {
                    if (owner == actionEpoch) {
                        _state.update { it.copy(playbackPending = false) }
                        onReady(prepared.entries)
                    }
                    return@launch
                }
                val entries = page.entries.filterNot { it.isBlocked() }.toMutableList()
                val pending = ArrayDeque(listOfNotNull(page.next) + page.sections.mapNotNull { it.next })
                val seen = mutableSetOf<String>()
                while (pending.isNotEmpty() && entries.size < 1000) {
                    val cursor = pending.removeFirst()
                    if (!seen.add(cursor)) continue
                    val next = repository.next(cursor)
                    entries += next.entries.filterNot { it.isBlocked() }
                    next.next?.let(pending::addLast)
                    next.sections.mapNotNull { it.next }.forEach(pending::addLast)
                }
                if (owner == actionEpoch) {
                    val complete = entries.filterNot { it.isBlocked() }.take(1000)
                    if (readOwner == epoch && !state.value.commandPending && state.value.page === page && filters == KeywordFilters.state.value.revision) {
                        preparedProgram = PreparedProgram(page, complete, readOwner, filters, now())
                    }
                    _state.update { it.copy(playbackPending = false) }
                    onReady(complete)
                }
            } catch (error: Exception) {
                if (error is CancellationException) currentCoroutineContext().ensureActive()
                if (owner == actionEpoch) { _state.update { it.copy(playbackPending = false) }; onFailure(error) }
            }
        }
    }

    fun onForeground() {
        val current = state.value
        if (current.page != null && !current.loading && lastLoadedAtMs > 0 && now() - lastLoadedAtMs >= STALE_MS) {
            tabs.clear()
            tabLoadedAtMs.clear()
            cachedFilters = emptyList()
            refresh(reuseFilterHandle = false)
        }
    }

    fun invalidateLibrary() {
        preparedProgram = null
        tabs.remove(MusicTab.Library)
        tabLoadedAtMs.remove(MusicTab.Library)
        val current = state.value
        if (current.tab == MusicTab.Library || current.request.browseId.startsWith("local:")) {
            cachedFilters = emptyList()
            refresh(reuseFilterHandle = false)
        }
    }

    fun resetSession() {
        cancelReads()
        write?.cancel()
        tabs.clear()
        tabLoadedAtMs.clear()
        cachedFilters = emptyList()
        navigationFilters = emptyList()
        lastLoadedAtMs = 0L
        stack.clear()
        _state.value = MusicState(state.value.tab, MusicRequest(state.value.tab.browseId))
        persist()
        refresh()
    }

    private fun cancelReads(preserveActions: Boolean = false) {
        preparedProgram = null
        epoch++
        read?.cancel()
        pageMoreJob?.cancel()
        pageMoreJob = null
        sectionMoreJobs.values.forEach { it.cancel() }
        sectionMoreJobs.clear()
        if (!preserveActions) {
            actionEpoch++
            playback?.cancel()
            playback = null
            _state.update { it.copy(commandPending = false, playbackPending = false, pendingCommandKey = null) }
        }
    }
    private fun MusicState.resting() = copy(
        loading = false,
        appending = false,
        appendFailed = false,
        appendingPage = false,
        pageAppendFailed = false,
        appendingSections = emptySet(),
        failedSections = emptySet(),
        commandPending = false,
        playbackPending = false,
        pendingCommandKey = null,
    )
    private fun persist() {
        saved["music_tab"] = state.value.tab.name
        saved["music_browse"] = state.value.request.browseId
        saved["music_params"] = state.value.request.params
        saved["music_filter"] = state.value.filterId
        saved["music_stack_filters"] = ArrayList(stack.flatMap {
            listOf(it.request.browseId, it.request.params.orEmpty(), it.filterId.orEmpty())
        })
    }

    private companion object {
        const val STALE_MS = 15 * 60 * 1000L
        const val PROGRAM_REUSE_MS = 60_000L
    }
}
