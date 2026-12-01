package com.hhst.youtubelite.search.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.core.ContinuationHistory
import com.hhst.youtubelite.core.WriteFeedback
import com.hhst.youtubelite.core.trafficChallenge
import com.hhst.youtubelite.data.media.MediaAvatarDirectory
import com.hhst.youtubelite.data.media.MediaException
import com.hhst.youtubelite.diagnostics.writeFailureNotice
import com.hhst.youtubelite.saves.domain.SaveRepository
import com.hhst.youtubelite.saves.presentation.SaveSheetController
import com.hhst.youtubelite.search.data.SearchScenario
import com.hhst.youtubelite.search.domain.*
import com.hhst.youtubelite.search.domain.SearchPage
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.hhst.youtubelite.watch.domain.VideoActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class SearchResultsViewModel(
    private val repository: SearchRepository,
    private val savedState: SavedStateHandle,
    query: String,
    scenario: SearchScenario = SearchScenario.Results,
    private var signedIn: Boolean? = null,
    private val videoActions: VideoActions? = null,
    saveRepository: SaveRepository? = null,
    private val avatars: MediaAvatarDirectory? = null,
) : ViewModel() {
    private val restoredQuery = savedState.get<String>("query") ?: query
    private val restoredFilters = SearchFilters(
        type = runCatching { SearchResultType.valueOf(savedState.get<String>(KEY_TYPE) ?: "") }
            .getOrDefault(SearchResultType.All),
        uploaded = runCatching { SearchUploadDate.valueOf(savedState.get<String>(KEY_DATE) ?: "") }
            .getOrDefault(SearchUploadDate.Anytime),
        selection = savedState.get<ArrayList<String>>(KEY_SELECTION)?.let { values -> runCatching {
            require(values.size in 4..20)
            SearchSelection(SearchItemKind.valueOf(values[0]), SearchUploadDate.valueOf(values[1]),
                SearchDuration.valueOf(values[2]), values.drop(4).mapTo(mutableSetOf()) { SearchFeature.valueOf(it) },
                SearchOrder.valueOf(values[3]))
        }.getOrNull() },
    )
    private val restoredOverlay = when (savedState.get<String>(KEY_OVERLAY)) {
        "search" -> SearchOverlay.Search
        "menu" -> savedState.get<String>(KEY_MENU_VIDEO)?.let { SearchOverlay.ItemMenu(it) }
        "playlist" -> savedState.get<String>(KEY_MENU_VIDEO)?.let { SearchOverlay.PlaylistMenu(it) }
        else -> SearchOverlay.None
    } ?: SearchOverlay.None
    private val _state = MutableStateFlow(
        SearchUiState(
            query = restoredQuery,
            content = scenario.initialContent(restoredQuery),
            overlay = restoredOverlay,
            draftQuery = savedState["draftQuery"] ?: restoredQuery,
            filters = restoredFilters,
            signedInPreview = signedIn ?: (restoredFilters.type == SearchResultType.All),
            filtersOpen = savedState[KEY_FILTERS_OPEN] ?: (savedState.get<String>(KEY_OVERLAY) == "filters"),
            live = videoActions != null,
        )
    )
    val uiState = _state.asStateFlow()
    private val navigation = Channel<SearchNavigationRequest>(Channel.BUFFERED)
    val navigationRequests = navigation.receiveAsFlow()
    private val notices = Channel<AppNotice>(Channel.BUFFERED)
    val actionNotices = notices.receiveAsFlow()
    /** Live save flow for the result menus; null in fixture builds, where typed exits stay the seam. */
    val saveSheet = saveRepository?.let {
        SaveSheetController(it, viewModelScope) { notice -> notices.trySend(notice) }
    }
    private var loadJob: Job? = null
    private var generation = 0
    private var pageJob: Job? = null
    private var sessionKey: Long? = null
    private var actionJob: Job? = null
    private var menuJob: Job? = null
    private var menuRevision = 0L
    private var sessionEpoch = 0L
    val writes = WriteFeedback()
    private var feedbackJob: Job? = null
    private var metadataJob: Job? = null
    private val metadataSlots = Semaphore(3)
    private val metadataRequested = mutableSetOf<String>()
    private val metadataTasks = mutableMapOf<String, Job>()
    private val metadataFailed = mutableSetOf<String>()
    private var metadataWindow = emptySet<String>()
    private var avatarJob: Job? = null
    private val avatarRequested = mutableSetOf<String>()
    private val continuations = ContinuationHistory()

    fun updateSession(signedIn: Boolean, key: Long) {
        val changed = sessionKey != null && sessionKey != key
        sessionKey = key
        this.signedIn = signedIn
        _state.update { it.copy(signedInPreview = signedIn) }
        if (changed) {
            sessionEpoch++
            writes.reset()
            // The old account's in-flight jobs and save targets must not survive the switch.
            actionJob?.cancel(); actionJob = null
            menuJob?.cancel()
            feedbackJob?.cancel(); feedbackJob = null
            saveSheet?.resetSession()
            // The old account's subscribe states belong to its session, not the results.
            _state.update { it.copy(subscriptions = emptyMap(), subscriptionsPending = emptySet(), verification = null) }
            overlay(SearchOverlay.None)
            load()
        }
    }

    init {
        savedState["query"] = _state.value.query
        persistOverlay(restoredOverlay)
        persistFilters(restoredFilters)
        savedState[KEY_FILTERS_OPEN] = _state.value.filtersOpen
        if (restoredQuery.isBlank()) {
            _state.update { it.copy(content = SearchContent.Empty("")) }; editSearch(true, "")
        } else if (scenario.loadsResults() && _state.value.content is SearchContent.Loading) load()
    }

    fun onAction(action: SearchAction) {
        when (action) {
            is SearchAction.VisibleResults -> if (action.query == _state.value.query && action.filters == _state.value.filters) {
                val page = (_state.value.content as? SearchContent.Results)?.page
                if (page != null) {
                    val rows = (if (action.filters.type == SearchResultType.Shorts) page.shorts else page.shorts + page.results).associateBy { it.id }
                    fillMissingMetadata(action.videoIds.mapNotNull(rows::get), generation)
                }
            }
            is SearchAction.RetrySource -> loadMore(cursorOverride = action.cursor)
            is SearchAction.OpenMusic -> navigation.trySend(SearchNavigationRequest.Music(action.entry))
            is SearchAction.MusicMenu -> navigation.trySend(SearchNavigationRequest.Music(action.entry, menu = true))
            SearchAction.LoadMore -> loadMore()
            SearchAction.AutomaticLoadMore -> loadMore(automatic = true)
            SearchAction.OpenSearch -> editSearch(true, uiState.value.query)
            SearchAction.CloseSearch -> editSearch(false, uiState.value.draftQuery)
            // Stale IME events can outlive the closed panel (older APIs); never re-open it.
            is SearchAction.QueryChanged -> if (uiState.value.searchOpen) editSearch(true, action.query)
            is SearchAction.SubmitSearch -> {
                val query = action.query.trim()
                if (query.isNotEmpty()) updateQuery(query)
            }
            is SearchAction.OpenResult -> {
                val page = (uiState.value.content as? SearchContent.Results)?.page
                val short = uiState.value.filters.type == SearchResultType.Shorts ||
                    (page != null && page.shorts.any { it.id == action.videoId } && page.results.none { it.id == action.videoId })
                navigation.trySend(if (short) SearchNavigationRequest.Shorts(action.videoId)
                    else SearchNavigationRequest.Watch(action.videoId))
            }
            is SearchAction.OpenPlaylist -> navigation.trySend(SearchNavigationRequest.Playlist(action.playlistId))
            is SearchAction.OpenPlaylistMenu -> overlay(SearchOverlay.PlaylistMenu(action.playlistId))
            SearchAction.SharePlaylist -> {
                val menu = uiState.value.overlay as? SearchOverlay.PlaylistMenu ?: return
                overlay(SearchOverlay.None)
                navigation.trySend(SearchNavigationRequest.SharePlaylist(menu.playlistId))
            }
            is SearchAction.Subscribe -> {
                val actions = videoActions
                if (actions == null) navigation.trySend(SearchNavigationRequest.Subscribe(action.channelId))
                else if (actionJob?.isActive != true) {
                    val target = _state.value.subscriptions[action.channelId] != true
                    val requestSession = sessionEpoch
                    _state.update { it.copy(subscriptionsPending = it.subscriptionsPending + action.channelId) }
                    actionJob = viewModelScope.launch {
                        try {
                            actions.subscribe(action.channelId, target)
                            currentCoroutineContext().ensureActive()
                            if (requestSession == sessionEpoch) _state.update { it.copy(subscriptions = it.subscriptions + (action.channelId to target)) }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: SignInRequiredException) { if (requestSession == sessionEpoch) notices.trySend(AppNotice.SignIn) }
                        catch (error: UnconfirmedActionException) { if (requestSession == sessionEpoch) notices.trySend(report("search_subscribe", error, action.channelId)) }
                        catch (error: Exception) { if (requestSession == sessionEpoch) notices.trySend(report("search_subscribe", error, action.channelId)) }
                        finally { if (requestSession == sessionEpoch) _state.update { it.copy(subscriptionsPending = it.subscriptionsPending - action.channelId) } }
                    }
                }
            }
            is SearchAction.OpenChannel -> if (action.channelId.isNotBlank())
                navigation.trySend(SearchNavigationRequest.Channel(action.channelId))
            is SearchAction.SelectDestination -> navigation.trySend(SearchNavigationRequest.Destination(action.destination))
            is SearchAction.OpenItemMenu -> {
                overlay(SearchOverlay.ItemMenu(action.videoId))
                loadMenu(action.videoId)
            }
            SearchAction.CloseItemMenu -> overlay(SearchOverlay.None)
            is SearchAction.MenuAction -> {
                val menu = uiState.value.overlay as? SearchOverlay.ItemMenu ?: return
                overlay(SearchOverlay.None)
                when {
                    action.action in setOf(SearchVideoMenuAction.Queue, SearchVideoMenuAction.Download) ->
                        navigation.trySend(SearchNavigationRequest.MenuAction(menu.videoId, action.action))
                    action.action == SearchVideoMenuAction.Share ->
                        navigation.trySend(SearchNavigationRequest.Share(menu.videoId))
                    action.action in setOf(SearchVideoMenuAction.NotInterested, SearchVideoMenuAction.DontRecommend) && videoActions != null ->
                        sendFeedback(menu.videoId, action.action)
                    saveSheet == null ->
                        navigation.trySend(SearchNavigationRequest.MenuAction(menu.videoId, action.action))
                    action.action == SearchVideoMenuAction.WatchLater -> saveSheet.saveWatchLater(menu.videoId)
                    action.action == SearchVideoMenuAction.SaveToPlaylist -> saveSheet.open(menu.videoId)
                    else -> Unit
                }
            }
            SearchAction.OpenFilters -> {
                val open = !uiState.value.filtersOpen
                showFilters(open)
                if (open) navigation.trySend(SearchNavigationRequest.Filters)
            }
            SearchAction.CloseFilters -> showFilters(false)
            is SearchAction.SelectResultType -> selectType(action.type)
            is SearchAction.SelectUploadDate -> selectDate(action.date)
            is SearchAction.SelectFilter -> if (!_state.value.refreshing && _state.value.content !is SearchContent.Loading) {
                _state.value.filterGroups.asSequence().flatMap { it.options.asSequence() }
                    .firstOrNull { it.id == action.optionId && it.available }?.let { option ->
                        load(keepContent = true, optionId = action.optionId, expected = option.selection?.filters())
                    }
            }
            is SearchAction.RemoveFeature -> {
                val state = _state.value
                val selection = state.filters.selection
                if (!state.refreshing && selection != null && action.feature in selection.features) {
                    load(keepContent = true, requestedFilters = state.filters.copy(
                        selection = selection.copy(features = selection.features - action.feature),
                    ))
                }
            }
            SearchAction.ResetFilters -> {
                load(keepContent = true, requestedFilters = SearchFilters())
            }
            SearchAction.VoiceSearch -> navigation.trySend(SearchNavigationRequest.VoiceSearch)
            SearchAction.OpenPageMenu -> navigation.trySend(SearchNavigationRequest.PageMenu)
            SearchAction.DismissVerification -> _state.update { it.copy(verification = null) }
            is SearchAction.OpenVerification -> navigation.trySend(SearchNavigationRequest.OpenVerification(action.challengeUrl))
            SearchAction.Retry -> load(keepContent = true)
        }
    }

    /** One typed retry after a completed `/sorry` verification; the host launcher calls this with the solved challenge. */
    fun verificationCompleted(challengeUrl: String?) {
        if (challengeUrl == null || uiState.value.verification?.challengeUrl != challengeUrl) return
        val page = (uiState.value.content as? SearchContent.Results)?.page
        val retry = page?.sources?.firstOrNull { it.verification?.challengeUrl == challengeUrl }?.retry
        onAction(SearchAction.DismissVerification)
        if (retry != null) loadMore(cursorOverride = retry) else onAction(SearchAction.Retry)
    }

    fun updateQuery(query: String) {
        editSearch(false, query)
        if (query == uiState.value.query) {
            val content = uiState.value.content
            if (content == SearchContent.Failed || content is SearchContent.Results && content.page.sources.any { it.failed }) {
                load(keepContent = true)
            }
            return
        }
        savedState["query"] = query
        _state.update { it.copy(query = query) }
        load()
    }

    private fun report(operation: String, error: Exception, channelId: String): AppNotice =
        writeFailureNotice(operation, error, mapOf("channel_id" to channelId))

    private fun menuItem(state: SearchUiState, videoId: String): SearchResult? {
        val page = (state.content as? SearchContent.Results)?.page ?: return null
        return page.results.firstOrNull { it.id == videoId } ?: page.shorts.firstOrNull { it.id == videoId }
    }

    /**
     * Reads the open card's own get_panel endpoint so its feedback rows carry real tokens;
     * cards without an endpoint carry inline tokens and unopened menus are never preloaded.
     */
    private fun loadMenu(videoId: String) {
        val state = _state.value
        val result = menuItem(state, videoId) ?: return
        if (!state.live || !state.signedInPreview) return
        if (sessionKey != null && result.feedbackGeneration != sessionKey) return
        menuJob?.cancel()
        val revision = ++menuRevision
        val requestGeneration = generation
        val requestSession = sessionEpoch
        fun ownsMenu() = revision == menuRevision && requestGeneration == generation && requestSession == sessionEpoch
        if (result.menuEndpoint == null) {
            _state.update { it.copy(menuLoading = false, menuFailed = false) }
            return
        }
        _state.update { it.copy(menuLoading = true, menuFailed = false) }
        menuJob = viewModelScope.launch {
            try {
                val resolved = repository.menu(result)
                currentCoroutineContext().ensureActive()
                if (!ownsMenu()) return@launch
                _state.update { current ->
                    if ((current.overlay as? SearchOverlay.ItemMenu)?.videoId != videoId) return@update current
                    if (sessionKey != null && resolved.feedbackGeneration != sessionKey) return@update current
                    val ready = current.content as? SearchContent.Results
                        ?: return@update current.copy(menuLoading = false)
                    // Only the capability fields move: the row keeps any avatar resolved meanwhile.
                    fun SearchResult.withCapabilities() = copy(notInterestedToken = resolved.notInterestedToken,
                        dontRecommendToken = resolved.dontRecommendToken, feedbackGeneration = resolved.feedbackGeneration)
                    current.copy(menuLoading = false, content = ready.copy(page = ready.page.copy(
                        results = ready.page.results.map { if (it.id == videoId) it.withCapabilities() else it },
                        shorts = ready.page.shorts.map { if (it.id == videoId) it.withCapabilities() else it })))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _state.update { current ->
                    if (!ownsMenu() || (current.overlay as? SearchOverlay.ItemMenu)?.videoId != videoId) current
                    else current.copy(menuLoading = false, menuFailed = true)
                }
            }
        }
    }

    private fun sendFeedback(videoId: String, action: SearchVideoMenuAction) {
        if (feedbackJob?.isActive == true) return
        val state = _state.value
        val result = menuItem(state, videoId)
            ?.takeIf { sessionKey != null && it.feedbackGeneration == sessionKey } ?: return
        val token = when (action) {
            SearchVideoMenuAction.NotInterested -> result.notInterestedToken
            SearchVideoMenuAction.DontRecommend -> result.dontRecommendToken
            else -> null
        }
        if (token.isNullOrBlank()) return
        val requestGeneration = generation
        val requestSession = sessionEpoch
        fun ownsFeedback() = requestGeneration == generation && requestSession == sessionEpoch
        overlay(SearchOverlay.None)
        feedbackJob = writes.launch(viewModelScope) {
            try {
                repository.feedback(result, action)
                currentCoroutineContext().ensureActive()
                if (!ownsFeedback()) return@launch
                _state.update { current ->
                    val ready = current.content as? SearchContent.Results ?: return@update current
                    fun keep(row: SearchResult) = !(row.id == videoId ||
                        action == SearchVideoMenuAction.DontRecommend && result.channelId.isNotBlank() && row.channelId == result.channelId)
                    current.copy(content = ready.copy(page = ready.page.copy(
                        results = ready.page.results.filter(::keep),
                        shorts = ready.page.shorts.filter(::keep))))
                }
                notices.trySend(AppNotice.Message("Removed from recommendations"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: SignInRequiredException) { if (ownsFeedback()) notices.trySend(AppNotice.SignIn) }
            catch (error: Exception) { if (ownsFeedback()) notices.trySend(writeFailureNotice(
                "search_feedback_${action.name.lowercase()}", error,
                mapOf("video_id" to videoId, "channel_id" to result.channelId),
                message = "Couldn't update recommendations. Try again.")) }
        }
    }

    private fun selectType(type: SearchResultType) {
        val kind = when (type) {
            SearchResultType.All -> SearchItemKind.ALL
            SearchResultType.Channels -> SearchItemKind.CHANNEL
            SearchResultType.Playlists -> SearchItemKind.PLAYLIST
            SearchResultType.Shorts -> SearchItemKind.SHORTS
            SearchResultType.Videos -> SearchItemKind.VIDEO
            else -> SearchItemKind.ALL
        }
        if (uiState.value.filters.type == type && uiState.value.filters.selection?.type.let { it == null || it == kind }) return
        val filters = uiState.value.filters.copy(type = type, selection = if (type in setOf(SearchResultType.Songs, SearchResultType.Albums, SearchResultType.Artists, SearchResultType.Podcasts, SearchResultType.Episodes)) null else uiState.value.filters.selection?.copy(type = kind))
        persistFilters(filters)
        _state.update { it.copy(filters = filters, signedInPreview = signedIn ?: (type == SearchResultType.All)) }
        load()
    }

    private fun selectDate(date: SearchUploadDate) {
        if (uiState.value.filters.uploaded == date) return
        val filters = uiState.value.filters.copy(uploaded = date, selection = uiState.value.filters.selection?.copy(uploaded = date))
        persistFilters(filters)
        load(keepContent = true, requestedFilters = filters)
    }

    private fun SearchSelection.filters(): SearchFilters = SearchFilters(
        type = when (type) {
            SearchItemKind.VIDEO, SearchItemKind.MOVIE -> SearchResultType.Videos
            SearchItemKind.CHANNEL -> SearchResultType.Channels
            SearchItemKind.PLAYLIST -> SearchResultType.Playlists
            SearchItemKind.SHORTS -> SearchResultType.Shorts
            SearchItemKind.ALL -> SearchResultType.All
        },
        uploaded = uploaded,
        selection = this,
    )

    private fun editSearch(open: Boolean, draft: String) {
        savedState["draftQuery"] = draft
        overlay(if (open) SearchOverlay.Search else SearchOverlay.None)
        _state.update { it.copy(draftQuery = draft) }
    }

    private fun overlay(next: SearchOverlay) {
        menuRevision++
        menuJob?.cancel()
        // The deferred-menu header state only exists while a result menu is open.
        _state.update {
            it.copy(overlay = next,
                menuLoading = it.menuLoading && next is SearchOverlay.ItemMenu,
                menuFailed = it.menuFailed && next is SearchOverlay.ItemMenu)
        }
        persistOverlay(next)
    }

    private fun persistOverlay(overlay: SearchOverlay) {
        savedState[KEY_OVERLAY] = when (overlay) {
            SearchOverlay.Search -> "search"
            is SearchOverlay.ItemMenu -> {
                savedState[KEY_MENU_VIDEO] = overlay.videoId
                "menu"
            }
            is SearchOverlay.PlaylistMenu -> {
                savedState[KEY_MENU_VIDEO] = overlay.playlistId
                "playlist"
            }
            SearchOverlay.None -> {
                savedState.remove<String>(KEY_MENU_VIDEO)
                "none"
            }
        }
    }

    private fun showFilters(open: Boolean) {
        savedState[KEY_FILTERS_OPEN] = open
        _state.update { it.copy(filtersOpen = open) }
    }

    private fun persistFilters(filters: SearchFilters) {
        savedState[KEY_TYPE] = filters.type.name
        savedState[KEY_DATE] = filters.uploaded.name
        savedState[KEY_SELECTION] = filters.selection?.let { selection ->
            arrayListOf(selection.type.name, selection.uploaded.name, selection.duration.name, selection.order.name)
                .apply { addAll(selection.features.sortedBy { it.name }.map { it.name }) }
        }
    }

    private fun load(keepContent: Boolean = false, optionId: String? = null, expected: SearchFilters? = null,
        requestedFilters: SearchFilters? = null) {
        val retained = uiState.value.content.takeIf { keepContent &&
            (it is SearchContent.Results || it is SearchContent.Empty) }?.let { content ->
            if (content is SearchContent.Results) content.copy(loadingMore = false,
                loadMoreFailed = content.loadMoreFailed || content.loadingMore) else content
        }
        val query = uiState.value.query
        val filters = requestedFilters ?: uiState.value.filters
        loadJob?.cancel()
        pageJob?.cancel()
        metadataJob?.cancel()
        metadataJob = Job(viewModelScope.coroutineContext[Job])
        metadataRequested.clear()
        metadataTasks.clear()
        metadataFailed.clear()
        metadataWindow = emptySet()
        avatarJob?.cancel()
        avatarJob = Job(viewModelScope.coroutineContext[Job])
        avatarRequested.clear()
        val requestGeneration = ++generation
        _state.update { it.copy(content = retained ?: SearchContent.Loading, refreshing = retained != null,
            menuLoading = false, menuFailed = false,
            filterGroups = if (retained != null) it.filterGroups else emptyList()) }
        loadJob = viewModelScope.launch {
            try {
                val updates = if (optionId == null) repository.searchUpdates(query, filters)
                else flowOf(if (expected == null) repository.selectFilter(query, optionId)
                    else repository.selectFilter(query, optionId, expected))
                var first = true
                updates.collect { incoming ->
                    if (requestGeneration != generation) return@collect
                    val applied = incoming.appliedFilters ?: filters
                    val current = (_state.value.content as? SearchContent.Results)?.page
                    val page = if (first || current == null) incoming else incoming.withRepairedRows(current)
                    if (first) continuations.clear()
                    persistFilters(applied)
                    _state.update { it.copy(filters = applied, filterGroups = page.filterGroups, refreshing = false,
                        verification = page.sources.firstNotNullOfOrNull { source -> source.verification } ?: it.verification,
                        content = page.content(query)) }
                    fillMissingAvatars(page)
                    // Warm only the first screen. The list requests remaining rows as they approach it.
                    fillMissingMetadata((if (applied.type == SearchResultType.Shorts) page.shorts else page.results).take(3), requestGeneration)
                    if (page.sources.none { it.loading }) {
                        (uiState.value.overlay as? SearchOverlay.ItemMenu)?.let { loadMenu(it.videoId) }
                    }
                    first = false
                }
            } catch (cancelled: CancellationException) {
                if (requestGeneration == generation) {
                    if (requestedFilters != null) persistFilters(uiState.value.filters)
                    _state.update { it.copy(content = retained ?: SearchContent.Failed, refreshing = false) }
                }
                throw cancelled
            } catch (failure: Exception) {
                if (requestGeneration != generation) return@launch
                val challenge = (failure as? MediaException)
                    ?.let(::trafficChallenge)
                if (requestedFilters != null) persistFilters(uiState.value.filters)
                _state.update { it.copy(content = retained ?: SearchContent.Failed, refreshing = false,
                    verification = challenge ?: it.verification) }
                if (retained != null) notices.trySend(AppNotice.Message("Couldn't refresh results. Try again."))
            }
        }
    }

    private fun fillMissingMetadata(visibleRows: List<SearchResult>, requestGeneration: Int) {
        val rows = visibleRows.distinctBy { it.id }.take(12)
        val wanted = rows.mapTo(mutableSetOf()) { it.id }
        // A failed or sparse card gets a new bounded attempt when the user returns to it.
        (wanted - metadataWindow).forEach { id -> if (metadataFailed.remove(id)) metadataRequested.remove(id) }
        metadataWindow = wanted
        // A quick fling must not queue details for every card it passes.
        metadataTasks.keys.filterNot(wanted::contains).forEach { id ->
            metadataTasks.remove(id)?.cancel()
            metadataRequested.remove(id)
        }
        val parent = metadataJob ?: return
        rows.filter { needsMetadata(it) && metadataRequested.add(it.id) }
            .forEach { row ->
                val task = viewModelScope.launch(parent, start = CoroutineStart.LAZY) rowRead@{
                    try {
                        // No local retry: the transport owns bounded retry and a successful
                        // /player response can legitimately omit an optional field.
                        val response = metadataSlots.withPermit { repository.metadata(row) }
                        if (generation != requestGeneration) return@rowRead
                        val resolved = row.withMissingDisplayFrom(response)
                        publishMetadata(row.id, resolved, requestGeneration)
                        if (needsMetadata(resolved)) metadataFailed += row.id
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        if (requestGeneration == generation) metadataFailed += row.id
                    }
                    finally {
                        if (metadataTasks[row.id] == coroutineContext[Job]) metadataTasks.remove(row.id)
                    }
                }
                metadataTasks[row.id] = task
                task.start()
            }
    }

    private fun publishMetadata(videoId: String, resolved: SearchResult, requestGeneration: Int) {
        if (generation != requestGeneration) return
        var changed = false
        _state.update { state ->
            val ready = state.content as? SearchContent.Results ?: return@update state
            fun List<SearchResult>.complete() = map { current ->
                if (current.id != videoId) current else {
                    // Completion cannot roll back avatars, capabilities or concurrent updates.
                    val completed = current.withMissingDisplayFrom(resolved)
                    if (completed == current) current else completed.also { changed = true }
                }
            }
            val results = ready.page.results.complete()
            val shorts = ready.page.shorts.complete()
            if (!changed) state else state.copy(content = ready.copy(page = ready.page.copy(results = results, shorts = shorts)))
        }
        // A newly recovered channel can load its avatar while the repair read is pending.
        if (changed) (_state.value.content as? SearchContent.Results)?.page?.let(::fillMissingAvatars)
    }

    private fun needsMetadata(row: SearchResult): Boolean {
        val state = _state.value
        val page = (state.content as? SearchContent.Results)?.page
        val short = state.filters.type == SearchResultType.Shorts ||
            (page != null && page.shorts.any { it.id == row.id } && page.results.none { it.id == row.id })
        return (row.views.isBlank() && (row.viewCount ?: -1) < 0) || row.channel.isBlank() || row.channelId.isBlank() ||
            row.badge != "LIVE" && (row.duration.isBlank() ||
                !short && row.age.isBlank())
    }

    /**
     * One shared, cached directory read per channel; the rewrite only touches rows
     * still missing their avatar, so a stale application is identity-safe.
     */
    private fun fillMissingAvatars(page: SearchPage) {
        val directory = avatars ?: return
        val resolved = (page.results + page.shorts)
            .filter { it.avatar.isNullOrBlank() && it.channelId.isNotBlank() && it.channelId !in avatarRequested }
            .distinctBy { it.channelId }
            .takeIf { it.isNotEmpty() } ?: return
        avatarRequested += resolved.map { it.channelId }
        val requestGeneration = generation
        viewModelScope.launch(avatarJob ?: return) {
            try {
                val applyAvatar: (String, String) -> Unit = { channelId, avatar ->
                    _state.update { state ->
                        if (generation != requestGeneration) return@update state
                        val ready = state.content as? SearchContent.Results ?: return@update state
                        state.copy(content = ready.copy(page = ready.page.copy(
                            results = ready.page.results.map { row ->
                                if (row.avatar.isNullOrBlank() && row.channelId == channelId) row.copy(avatar = avatar) else row
                            },
                            shorts = ready.page.shorts.map { row ->
                                if (row.avatar.isNullOrBlank() && row.channelId == channelId) row.copy(avatar = avatar) else row
                            },
                        )))
                    }
                }
                val requestedIds = resolved.map { it.channelId }.toSet()
                directory.resolveAll(requestedIds, applyAvatar)
                val current = (_state.value.content as? SearchContent.Results)?.page
                val pending = (current?.results.orEmpty() + current?.shorts.orEmpty())
                    .filter { it.channelId in requestedIds && it.avatar.isNullOrBlank() }.map { it.channelId }.distinct()
                if (pending.isNotEmpty()) {
                    // Let the directory's short transport backoff expire before one repair read.
                    delay(5_100)
                    if (requestGeneration == generation) directory.resolveAll(pending, applyAvatar)
                }
            } finally {
                if (requestGeneration == generation) avatarRequested.removeAll(resolved.map { it.channelId }.toSet())
            }
        }
    }

    private fun loadMore(automatic: Boolean = false, cursorOverride: String? = null) {
        if (_state.value.refreshing) return
        val ready = _state.value.content as? SearchContent.Results ?: return
        val cursor = cursorOverride ?: ready.page.nextCursor ?: return
        if (ready.loadingMore) return
        if (automatic && ready.automaticPagingPaused) return
        val requestedGeneration = generation
        val query = _state.value.query
        val filters = _state.value.filters
        _state.update { it.copy(content = ready.copy(loadingMore = true, loadMoreFailed = false)) }
        pageJob = viewModelScope.launch {
            try {
                val page = repository.next(query, filters, cursor)
                if (requestedGeneration != generation) return@launch
                val currentPage = (_state.value.content as? SearchContent.Results)?.page ?: return@launch
                val combined = if (page.accumulated) page.withRepairedRows(currentPage) else currentPage.copy(
                    results = mergeResults(currentPage.results, page.results),
                    playlists = (currentPage.playlists + page.playlists).distinctBy { it.id },
                    channels = (currentPage.channels + page.channels).distinctBy { it.id },
                    shorts = mergeResults(currentPage.shorts, page.shorts),
                    nextCursor = continuations.nextAfter(cursor, page.nextCursor),
                )
                val addedCards = combined.results.size > currentPage.results.size || combined.shorts.size > currentPage.shorts.size ||
                    combined.channels.size > currentPage.channels.size || combined.playlists.size > currentPage.playlists.size || combined.music.size > currentPage.music.size
                _state.update { state -> state.copy(
                    verification = combined.sources.firstNotNullOfOrNull { it.verification } ?: state.verification,
                    filterGroups = combined.filterGroups,
                    content = combined.content(query, emptyAutoLoads = if (addedCards) 0 else ready.emptyAutoLoads + 1),
                ) }
                fillMissingAvatars(combined)
            } catch (cancelled: CancellationException) {
                if (requestedGeneration == generation) _state.update { state ->
                    state.copy(content = (state.content as? SearchContent.Results)?.copy(
                        loadingMore = false, loadMoreFailed = true) ?: state.content)
                }
                throw cancelled
            }
            catch (failure: Exception) {
                if (requestedGeneration != generation) return@launch
                val challenge = (failure as? MediaException)
                    ?.let(::trafficChallenge)
                _state.update { state -> state.copy(content = (state.content as? SearchContent.Results)?.copy(
                    loadingMore = false, loadMoreFailed = true) ?: state.content, verification = challenge ?: state.verification) }
            }
        }
    }

    override fun onCleared() { navigation.close() }

    private fun SearchPage.content(query: String, emptyAutoLoads: Int = 0): SearchContent =
        if (results.isEmpty() && shorts.isEmpty() && channels.isEmpty() && playlists.isEmpty() &&
            music.isEmpty() && sources.none { it.failed || it.loading } && nextCursor == null) SearchContent.Empty(query)
        else SearchContent.Results(this, emptyAutoLoads = emptyAutoLoads)

    private fun SearchPage.withRepairedRows(previous: SearchPage): SearchPage {
        val videoMetadata = previous.results.associateBy { it.id }
        val shortMetadata = previous.shorts.associateBy { it.id }
        return copy(results = results.map { videoMetadata[it.id]?.withMissingDisplayFrom(it) ?: it },
            shorts = shorts.map { shortMetadata[it.id]?.withMissingDisplayFrom(it) ?: it })
    }

    private fun mergeResults(loaded: List<SearchResult>, incoming: List<SearchResult>): List<SearchResult> {
        val unique = linkedMapOf<String, SearchResult>()
        (loaded + incoming).forEach { row -> unique[row.id] = unique[row.id]?.withMissingDisplayFrom(row) ?: row }
        return unique.values.toList()
    }

    private companion object {
        const val KEY_OVERLAY = "overlay"
        const val KEY_MENU_VIDEO = "menuVideo"
        const val KEY_TYPE = "filterType"
        const val KEY_DATE = "filterUpload"
        const val KEY_SELECTION = "filterSelection"
        const val KEY_FILTERS_OPEN = "filtersOpen"
    }
}
