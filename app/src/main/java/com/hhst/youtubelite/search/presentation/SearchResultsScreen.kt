package com.hhst.youtubelite.search.presentation
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.ui.components.SwipeTabContent
import com.hhst.youtubelite.ui.components.rememberSwipeTabsState
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween

import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordContent
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.core.HapticsController
import com.hhst.youtubelite.dearrow.VideoArtwork
import com.hhst.youtubelite.dearrow.rememberDeArrowTitle
import com.hhst.youtubelite.home.presentation.LoadingSpinner
import com.hhst.youtubelite.home.presentation.PillButton
import com.hhst.youtubelite.playlist.presentation.PlaylistSearchList
import com.hhst.youtubelite.playlist.presentation.PlaylistSearchRow
import com.hhst.youtubelite.playlist.presentation.PlaylistShareSheet
import com.hhst.youtubelite.search.domain.*
import com.hhst.youtubelite.ui.components.PagingFooter
import com.hhst.youtubelite.ui.components.SearchRows
import com.hhst.youtubelite.ui.design.*
import com.hhst.youtubelite.ui.design.Artwork
import com.hhst.youtubelite.ui.design.CollapsingAppBar
import com.hhst.youtubelite.ui.design.appDescription
import com.hhst.youtubelite.ui.design.labelResource
import com.hhst.youtubelite.ui.design.rememberAppBarCollapseState
import com.hhst.youtubelite.watch.domain.WatchProvisionalStore
import com.hhst.youtubelite.watch.domain.toProvisional
import kotlinx.coroutines.flow.distinctUntilChanged
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.music.presentation.MusicRow
import com.hhst.youtubelite.ui.components.MainNavigationBar

@Composable
fun SearchResultsScreen(
    state: SearchUiState,
    onAction: (SearchAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    searchRows: SearchRows? = null,
) {
    val policy by KeywordFilters.state.collectAsState()
    val visible = remember(state, policy) {
        if (!policy.rules.active) state else {
            val content = state.content as? SearchContent.Results
            val page = content?.page?.let { page ->
                page.copy(results = page.results.filter(KeywordContent::allows),
                    shorts = page.shorts.filter(KeywordContent::allows),
                    channels = page.channels.filter(KeywordContent::allows),
                    playlists = page.playlists.filter(KeywordContent::allows),
                    music = page.music.filterNot { policy.rules.blocks(it.title, it.artists.joinToString { artist -> artist.title }) })
            }
            val overlay = when (val current = state.overlay) {
                is SearchOverlay.ItemMenu -> current.takeIf { menu ->
                    page?.results?.any { it.id == menu.videoId } == true ||
                        page?.shorts?.any { it.id == menu.videoId } == true
                } ?: SearchOverlay.None
                is SearchOverlay.PlaylistMenu -> current.takeIf { menu ->
                    page?.playlists?.any { it.id == menu.playlistId } == true
                } ?: SearchOverlay.None
                else -> current
            }
            state.copy(content = if (content != null && page != null) content.copy(page = page) else state.content,
                overlay = overlay)
        }
    }
    LaunchedEffect(state.overlay, visible.overlay) {
        if (visible.overlay != state.overlay) onAction(SearchAction.CloseItemMenu)
    }
    key(policy.revision) {
        SearchResultsContent(visible, onAction, onBack, modifier, searchRows) { id ->
            if ((visible.overlay as? SearchOverlay.ItemMenu)?.videoId == id) onAction(SearchAction.CloseItemMenu)
        }
    }
}

@Composable
private fun SearchResultsContent(
    state: SearchUiState,
    onAction: (SearchAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
    searchRows: SearchRows?,
    onFiltered: (String) -> Unit,
) {
    val appBar = rememberAppBarCollapseState(state.query, enabled = !state.searchOpen && state.overlay == SearchOverlay.None)
    AppTheme {
        val mediaSession by MediaSession.changes.collectAsState()
        val hideShorts = LocalHideShorts.current
        val typeTabs = SearchResultType.entries.filterNot { hideShorts && it == SearchResultType.Shorts }
        val swipeTabs = rememberSwipeTabsState(typeTabs, state.filters.type)
        LaunchedEffect(hideShorts, state.filters.type) {
            if (hideShorts && state.filters.type == SearchResultType.Shorts) onAction(SearchAction.SelectResultType(SearchResultType.All))
        }
        BoxWithConstraints(modifier.fillMaxSize().nestedScroll(appBar.connection).background(DesignTokens.Background).testTag("search-results")) {
            val width = maxWidth.value
            val height = maxHeight.value
            val contentFilters = state.filters.copy(type = SearchResultType.All,
                selection = state.filters.selection?.copy(type = SearchItemKind.ALL))
            val scrollKey = Triple(state.query, contentFilters, mediaSession.generation)
            val lists = SearchResultType.entries.associateWith { type ->
                key(scrollKey, type) { rememberLazyListState() }
            }
            val shortGrids = SearchResultType.entries.associateWith { type ->
                key(scrollKey, type) { rememberLazyGridState() }
            }
            val shortShelves = SearchResultType.entries.associateWith { type ->
                key(scrollKey, type) { rememberLazyListState() }
            }
            val listState = lists.getValue(state.filters.type)
            val shortsState = shortGrids.getValue(state.filters.type)
            val shortsShelfState = shortShelves.getValue(state.filters.type)
            // A new query or filter starts a new list; restoring the page keeps its scroll.
            var appliedQuery by remember { mutableStateOf(state.query) }
            var appliedFilters by remember { mutableStateOf(contentFilters) }
            LaunchedEffect(state.query, contentFilters) {
                if (state.query != appliedQuery || contentFilters != appliedFilters) {
                    shortsState.scrollToItem(0)
                    shortsShelfState.scrollToItem(0)
                    appliedQuery = state.query
                    appliedFilters = contentFilters
                    if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                        listState.scrollToItem(0)
                    }
                }
            }
            val ready = state.content as? SearchContent.Results
            val rows by rememberUpdatedState(if (state.filters.type == SearchResultType.Shorts)
                ready?.page?.shorts.orEmpty() else ready?.page?.results.orEmpty())
            val shortRows by rememberUpdatedState(ready?.page?.shorts.orEmpty())
            val dispatch by rememberUpdatedState(onAction)
            LaunchedEffect(listState, shortsState, shortsShelfState, state.query, state.filters, hideShorts) {
                if (state.filters.type != SearchResultType.All && state.filters.type != SearchResultType.Shorts) return@LaunchedEffect
                snapshotFlow {
                    if (state.filters.type == SearchResultType.Shorts) {
                        val visible = shortsState.layoutInfo.visibleItemsInfo
                        val first = visible.firstOrNull()?.index ?: return@snapshotFlow emptyList<String>()
                        val last = (visible.lastOrNull()?.index ?: first) + 3
                        rows.subList(first.coerceAtMost(rows.size), (last + 1).coerceAtMost(rows.size)).map { it.id }
                    } else {
                        val visibleItems = listState.layoutInfo.visibleItemsInfo
                        val visible = visibleItems.mapNotNull {
                            (it.key as? String)?.takeIf { key -> key.startsWith("video:") }?.removePrefix("video:")
                        }
                        val last = rows.indexOfLast { it.id == visible.lastOrNull() }
                        val videos = if (last < 0) emptyList() else visible + rows.drop(last + 1).take(3).map { it.id }
                        val shorts = if (!hideShorts && visibleItems.any { it.key == "shorts" }) {
                            val cards = shortsShelfState.layoutInfo.visibleItemsInfo
                            val first = cards.firstOrNull()?.index ?: 0
                            val end = (cards.lastOrNull()?.index ?: first) + 4
                            shortRows.subList(first.coerceAtMost(shortRows.size), end.coerceAtMost(shortRows.size)).map { it.id }
                        } else emptyList()
                        (videos + shorts).distinct()
                    }
                }.distinctUntilChanged().collect { ids ->
                    if (ids.isNotEmpty()) dispatch(SearchAction.VisibleResults(state.query, state.filters, ids))
                }
            }
            val footer: (@Composable () -> Unit)? = if (ready != null &&
                (ready.page.nextCursor != null || ready.loadingMore || ready.loadMoreFailed)) {
                {
                    if (ready.automaticPagingPaused && !ready.loadingMore && !ready.loadMoreFailed) {
                        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("search-load-more"), contentAlignment = Alignment.Center) {
                            PillButton(stringResource(R.string.load_more)) { onAction(SearchAction.LoadMore) }
                        }
                    } else PagingFooter(ready.loadingMore, ready.loadMoreFailed) {
                        onAction(if (ready.loadMoreFailed) SearchAction.LoadMore else SearchAction.AutomaticLoadMore)
                    }
                }
            } else null
            val barFilterGroups = remember(state.filterGroups, state.live) {
                if (state.live) state.filterGroups.filterNot { it.dimension == SearchDimension.TYPE }
                else state.filterGroups
            }
            val hasAvailableFilters = !state.live || barFilterGroups.any { group ->
                group.options.any { (it.available || it.selected) && !(hideShorts && it.kind == SearchItemKind.SHORTS) }
            }
            val hasActiveFilters = barFilterGroups.any { it.isActive(hideShorts) } ||
                (!state.live && state.filters.type != SearchResultType.All) ||
                state.filters.uploaded != SearchUploadDate.Anytime
            val backgroundHidden = state.searchOpen || state.overlay is SearchOverlay.ItemMenu || state.overlay is SearchOverlay.PlaylistMenu
            Column(Modifier.fillMaxSize().then(if (backgroundHidden) Modifier.clearAndSetSemantics {} else Modifier)) {
                CollapsingAppBar(appBar) {
                    SearchTopBar(state.query, hasAvailableFilters, hasActiveFilters, state.filtersOpen, onAction, onBack)
                }

                if (state.live) {
                    val density = LocalDensity.current
                    val motionScale = LocalMotionScale.current
                    val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
                    val extraHeight = with(density) { (20.sp.toDp() - 20.dp).coerceAtLeast(0.dp) }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().height(48.dp + extraHeight),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        items(typeTabs) { type ->
                            val selected = state.filters.type == type
                            val interactions = rememberAppInteractions()
                            val fraction = swipeTabs.fraction(type)
                            val chipBg = lerpColor(DesignTokens.Surface, DesignTokens.Ink, fraction)
                            val chipInk = lerpColor(DesignTokens.Ink, DesignTokens.Background, fraction)
                            Box(
                                Modifier
                                    .height(32.dp + extraHeight)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(chipBg)
                                    .appStateLayer(interactions, 8.dp)
                                    .hoverable(interactions)
                                    .selectable(
                                        selected = selected,
                                        interactionSource = interactions,
                                        indication = null,
                                        role = Role.Tab,
                                    ) {
                                        haptic()
                                        onAction(SearchAction.SelectResultType(type))
                                    }
                                    .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(
                                    stringResource(type.labelResource),
                                    size = 14,
                                    line = 20,
                                    weight = FontWeight.Medium,
                                    color = chipInk,
                                )
                            }
                        }
                    }
                }
                val motion = LocalMotionScale.current
                AnimatedVisibility(visible = state.filtersOpen && hasAvailableFilters,
                    enter = if (motion > 0f) expandVertically(tween(motionDuration(160, motion), easing = AppMotion.Spatial)) else EnterTransition.None,
                    exit = if (motion > 0f) shrinkVertically(tween(motionDuration(100, motion))) else ExitTransition.None) {
                    SearchFilterBar(state.filters, barFilterGroups, state.live,
                        state.content !is SearchContent.Loading, state.refreshing, hasActiveFilters, onAction)
                }
                SwipeTabContent(
                    tabs = typeTabs,
                    selected = state.filters.type,
                    state = state,
                    onSelect = { onAction(SearchAction.SelectResultType(it)) },
                    emptyState = { state.copy(filters = state.filters.copy(type = it), content = SearchContent.Loading) },
                    retainContent = { current, previous ->
                        if (current.content == SearchContent.Loading && previous.content is SearchContent.Results)
                            current.copy(content = previous.content) else current
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    enabled = !backgroundHidden && state.overlay == SearchOverlay.None,
                    resetKey = scrollKey,
                    swipeState = swipeTabs,
                ) { state, active ->
                    val pageAction: (SearchAction) -> Unit = { if (active) onAction(it) }
                    val listState = lists.getValue(state.filters.type)
                    val shortsState = shortGrids.getValue(state.filters.type)
                    val shortsShelfState = shortShelves.getValue(state.filters.type)
                    RefreshableContent(value = state, refreshing = state.refreshing || state.content == SearchContent.Loading,
                        onRefresh = { pageAction(SearchAction.Retry) }, modifier = Modifier.fillMaxSize(),
                        enabled = !backgroundHidden && state.overlay == SearchOverlay.None, contentKey = Triple(state.query, state.filters, state.signedInPreview), tag = "search-refresh",
                        retainContentInState = true,
                        canPull = { if (state.filters.type == SearchResultType.Shorts) !shortsState.canScrollBackward else !listState.canScrollBackward }) { state ->
                        when (val content = state.content) {
                            SearchContent.Loading -> SearchSkeleton(width, height, state.filters.type)
                            SearchContent.Failed -> if (state.verification != null) VerificationCard(
                                state.verification,
                                onVerify = { pageAction(SearchAction.OpenVerification(state.verification!!.challengeUrl)) },
                                onDismiss = { pageAction(SearchAction.DismissVerification) },
                                modifier = Modifier.testTag("search-verification"),
                            ) else SearchFailed(pageAction)
                            is SearchContent.Empty -> SearchNoResults(content.query, state.filters.type)
                            is SearchContent.Results -> {
                                val page = content.page
                                val specialized = state.filters.type == SearchResultType.Channels ||
                                    state.filters.type == SearchResultType.Shorts ||
                                    state.filters.type == SearchResultType.Playlists && page.music.isEmpty()
                                if (specialized) Column(Modifier.fillMaxSize()) {
                                    page.sources.filter { it.failed || it.loading }.forEach { SearchSourceStatus(it, pageAction) }
                                    when (state.filters.type) {
                                        SearchResultType.Playlists -> PlaylistSearchList(page.playlists, width, height, listState,
                                            { pageAction(SearchAction.OpenPlaylist(it)) }, { pageAction(SearchAction.OpenChannel(it)) },
                                            { pageAction(SearchAction.OpenPlaylistMenu(it)) }, footer)
                                        SearchResultType.Channels -> ChannelResultsList(page.channels, listState, pageAction, footer,
                                            state.subscriptions, state.subscriptionsPending)
                                        else -> ShortsResultsList(page.shorts, shortsState, pageAction, footer, onFiltered)
                                    }
                                } else if (page.results.isEmpty() && page.channels.isEmpty() &&
                                    page.playlists.isEmpty() && (hideShorts || page.shorts.isEmpty()) &&
                                    page.music.isEmpty() && page.sources.none { it.failed || it.loading } && page.nextCursor == null) {
                                    SearchNoResults(state.query, state.filters.type)
                                } else SearchList(page, width, height, listState, shortsShelfState, pageAction, footer,
                                    state.subscriptions, state.subscriptionsPending, onFiltered)
                            }
                        }
                        state.verification?.let { challenge ->
                            VerificationBanner(challenge,
                                onVerify = { pageAction(SearchAction.OpenVerification(challenge.challengeUrl)) },
                                onDismiss = { pageAction(SearchAction.DismissVerification) },
                                modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 12.dp, vertical = 8.dp)
                                    .testTag("search-verification-banner"))
                        }
                    }
                }
                MainNavigationBar("search", state.signedInPreview, null, selected = null) {
                    onAction(SearchAction.SelectDestination(SearchDestination.valueOf(it.name)))
                }
            }
            if (state.searchOpen) SearchPanel(
                query = state.draftQuery,
                suggestions = searchRows?.suggestions ?: if (state.draftQuery.isBlank()) emptyList() else listOf(
                    state.draftQuery.trim(), "${state.draftQuery.trim()} documentary",
                    "${state.draftQuery.trim()} music", "${state.draftQuery.trim()} live",
                ).distinct(),
                history = searchRows?.history.orEmpty(),
                onRemoveHistory = searchRows?.onRemove,
                onQueryChanged = { onAction(SearchAction.QueryChanged(it)) },
                onSubmit = { onAction(SearchAction.SubmitSearch(it)); searchRows?.onSubmit?.invoke(it) },
                onClose = { onAction(SearchAction.CloseSearch) },
                onVoiceSearch = { onAction(SearchAction.VoiceSearch) },
            )
            (state.overlay as? SearchOverlay.ItemMenu)?.let { menu ->
                // Production rows mirror the card's real capabilities: feedback rows appear only once its own tokens were resolved for this session; fixture menus keep the full typed row set.
                val page = (state.content as? SearchContent.Results)?.page
                val target = page?.results?.firstOrNull { it.id == menu.videoId }
                    ?: page?.shorts?.firstOrNull { it.id == menu.videoId }
                val menuActions = if (state.live) buildList {
                    addAll(listOf(SearchVideoMenuAction.Queue, SearchVideoMenuAction.Download,
                        SearchVideoMenuAction.WatchLater, SearchVideoMenuAction.SaveToPlaylist, SearchVideoMenuAction.Share))
                    if (state.signedInPreview && !target?.notInterestedToken.isNullOrBlank())
                        add(SearchVideoMenuAction.NotInterested)
                    if (state.signedInPreview && !target?.dontRecommendToken.isNullOrBlank())
                        add(SearchVideoMenuAction.DontRecommend)
                } else SearchVideoMenuAction.entries
                MenuBottomSheet(
                    items = menuActions.map {
                        MenuSheetItem(it.icon(), stringResource(it.labelResource), "search-menu-${it.name}")
                    },
                    onDismiss = { onAction(SearchAction.CloseItemMenu) },
                    onSelect = { index ->
                        onAction(SearchAction.MenuAction(menuActions[index]))
                    },
                    tag = "search-video-menu",
                    paneTitle = stringResource(R.string.ui_video_actions),
                    header = if (state.menuLoading || state.menuFailed) ({
                        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
                            if (state.menuLoading) Box(Modifier.testTag("search-menu-loading")) { LoadingSpinner() }
                            else AppText(stringResource(R.string.retry), size = 14, line = 20,
                                modifier = Modifier.testTag("search-menu-retry").clickable(role = Role.Button) {
                                    onAction(SearchAction.OpenItemMenu(menu.videoId))
                                }.padding(horizontal = 16.dp, vertical = 12.dp))
                        }
                    }) else null,
                )
            }
            if (state.overlay is SearchOverlay.PlaylistMenu) PlaylistShareSheet(
                { onAction(SearchAction.CloseItemMenu) }, { onAction(SearchAction.SharePlaylist) })
        }
    }
}

private fun SearchVideoMenuAction.icon(): AppIcon = when (this) {
    SearchVideoMenuAction.Queue -> AppIcon.QueueAdd
    SearchVideoMenuAction.Download -> AppIcon.Download
    SearchVideoMenuAction.WatchLater -> AppIcon.Clock
    SearchVideoMenuAction.SaveToPlaylist -> AppIcon.Bookmark
    SearchVideoMenuAction.Share -> AppIcon.Share
    SearchVideoMenuAction.NotInterested -> AppIcon.Block
    SearchVideoMenuAction.DontRecommend -> AppIcon.Close
}

/** Inline dual-select strip sampled below the 48-high bar; selections apply immediately. */
@Composable
private fun SearchFilterBar(    filters: SearchFilters,
    groups: List<SearchFilterGroup>,
    live: Boolean,
    enabled: Boolean,
    refreshing: Boolean,
    hasActiveFilters: Boolean,
    onAction: (SearchAction) -> Unit,
) {
    val density = LocalDensity.current
    val hideShorts = LocalHideShorts.current
    val textHeight = with(density) { SearchResultsLayout.FILTER_TEXT_SIZE.sp.toDp() }
    val chipHeight = maxOf(SearchResultsLayout.FILTER_GROUP_HEIGHT.dp, textHeight + 14.dp)
    val barHeight = chipHeight + 16.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val barWidth = minOf(maxWidth.value, SearchResultsLayout.COLUMN_MAX_WIDTH)
        Box(Modifier.fillMaxWidth().height(barHeight).testTag("search-filter-bar-host"),
            contentAlignment = Alignment.TopCenter) {
            Box(
                Modifier.width(barWidth.dp).fillMaxHeight().testTag("search-filter-bar"),
            ) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = SearchResultsLayout.FILTER_BAR_PADDING.dp, vertical = 8.dp)
                        .horizontalScroll(rememberScrollState()).testTag("search-filter-groups"),
                    horizontalArrangement = Arrangement.spacedBy(SearchResultsLayout.FILTER_GROUP_GAP.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (groups.isNotEmpty()) {
                        groups.forEachIndexed { index, group ->
                            val options = group.options.filter { (it.available || it.selected) &&
                                !(hideShorts && it.kind == SearchItemKind.SHORTS) }
                            if (options.isNotEmpty()) {
                                val multiselect = group.dimension == SearchDimension.FEATURES
                                val selected = options.filter { it.selected }
                                val label = if (multiselect) {
                                    SearchFilterOption(null, group.title, false, false)
                                } else selected.singleOrNull() ?: SearchFilterOption(null, group.title, true, false)
                                SelectField(tag = when (group.dimension) {
                                    SearchDimension.TYPE -> "search-filter-type"
                                    SearchDimension.UPLOAD_DATE -> "search-filter-date"
                                    SearchDimension.DURATION -> "search-filter-duration"
                                    SearchDimension.FEATURES -> "search-filter-features"
                                    SearchDimension.ORDER -> "search-filter-order"
                                    null -> "search-filter-native-$index"
                                }, selected = label, options = options,
                                    labelOf = { it.title }, minWidth = SearchResultsLayout.FILTER_TYPE_MIN_WIDTH,
                                    chipHeight = chipHeight, enabled = enabled,
                                    active = group.isActive(hideShorts), title = group.title,
                                    checked = if (multiselect) ({ option -> option.selected }) else null,
                                    optionEnabled = { option ->
                                        !refreshing && (option.available || multiselect && option.selected && option.feature != null)
                                    },
                                    onSelect = { option ->
                                        val id = option.id
                                        val feature = option.feature
                                        if (id != null && option.available) onAction(SearchAction.SelectFilter(id))
                                        else if (multiselect && option.selected && feature != null) {
                                            onAction(SearchAction.RemoveFeature(feature))
                                        }
                                    })
                            }
                        }
                        if (hasActiveFilters) {
                            SearchFilterResetChip(chipHeight) { onAction(SearchAction.ResetFilters) }
                        }
                    } else if (!live) {
                        SelectField(
                            tag = "search-filter-type",
                            selected = filters.type,
                            options = SearchResultType.entries.filterNot { hideShorts && it == SearchResultType.Shorts },
                            labelOf = { stringResource(it.labelResource) },
                            minWidth = SearchResultsLayout.FILTER_TYPE_MIN_WIDTH,
                            chipHeight = chipHeight,
                            active = filters.type != SearchResultType.All,
                            onSelect = { onAction(SearchAction.SelectResultType(it)) },
                        )
                        SelectField(
                            tag = "search-filter-date",
                            selected = filters.uploaded,
                            options = SearchUploadDate.entries,
                            labelOf = { stringResource(it.labelResource) },
                            minWidth = SearchResultsLayout.FILTER_DATE_MIN_WIDTH,
                            chipHeight = chipHeight,
                            active = filters.uploaded != SearchUploadDate.Anytime,
                            onSelect = { onAction(SearchAction.SelectUploadDate(it)) },
                        )
                        if (hasActiveFilters) {
                            SearchFilterResetChip(chipHeight) { onAction(SearchAction.ResetFilters) }
                        }
                    }
                }
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(1.dp)
                        .background(DesignTokens.Border.copy(alpha = SearchResultsLayout.FILTER_DIVIDER_ALPHA))
                        .testTag("search-filter-divider"),
                )
            }
        }
    }
}

@Composable
private fun SearchFilterResetChip(chipHeight: Dp, onClick: () -> Unit) {
    Row(
        Modifier.height(chipHeight).testTag("search-filter-reset")
            .clip(RoundedCornerShape(8.dp))
            .background(DesignTokens.Surface)
            .border(1.dp, DesignTokens.Border.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AppIcon(AppIcon.Close, Modifier.size(16.dp), color = DesignTokens.Ink)
        AppText(stringResource(R.string.reset), size = 14, line = 20, weight = FontWeight.Medium, maxLines = 1)
    }
}

private fun SearchFilterGroup.isActive(hideShorts: Boolean): Boolean {
    val visible = options.filter { (it.available || it.selected) && !(hideShorts && it.kind == SearchItemKind.SHORTS) }
    val selected = visible.filter { it.selected }
    if (selected.isEmpty()) return false
    return selected.any { option ->
        val sel = option.selection
        when {
            sel != null -> when (dimension) {
                SearchDimension.TYPE -> sel.type != SearchItemKind.ALL
                SearchDimension.UPLOAD_DATE -> sel.uploaded != SearchUploadDate.Anytime
                SearchDimension.DURATION -> sel.duration != SearchDuration.ANY
                SearchDimension.FEATURES -> sel.features.isNotEmpty()
                SearchDimension.ORDER -> sel.order != SearchOrder.RELEVANCE
                null -> sel != SearchSelection()
            }
            dimension == SearchDimension.FEATURES -> option.id != null || visible.indexOf(option) > 0
            else -> visible.indexOf(option) > 0
        }
    }
}

@Composable
private fun SearchTopBar(
    query: String,
    hasAvailableFilters: Boolean,
    hasActiveFilters: Boolean,
    filtersOpen: Boolean,
    onAction: (SearchAction) -> Unit,
    onBack: () -> Unit,
) {
    val fieldHeight = maxOf(32.dp, with(LocalDensity.current) { 22.sp.toDp() })
    val barHeight = maxOf(SearchResultsLayout.TOP_BAR_HEIGHT.dp, fieldHeight)
    val motionScale = LocalMotionScale.current
    val filterHighlighted = filtersOpen || hasActiveFilters
    val filterBg by animateColorAsState(
        targetValue = if (filterHighlighted) DesignTokens.Ink else Color.Transparent,
        animationSpec = tween(motionDuration(150, motionScale)),
        label = "search-filter-btn-bg",
    )
    val filterInk by animateColorAsState(
        targetValue = if (filterHighlighted) DesignTokens.Background else DesignTokens.Ink,
        animationSpec = tween(motionDuration(150, motionScale)),
        label = "search-filter-btn-ink",
    )
    Row(Modifier.fillMaxWidth().height(barHeight).background(DesignTokens.Background)
        .testTag("search-topbar"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(53.dp), contentAlignment = Alignment.CenterStart) {
            AppIconButton(AppIcon.Back, stringResource(R.string.a11y_back), onClick = onBack)
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Box(Modifier.align(Alignment.CenterStart).fillMaxWidth().height(fieldHeight)
                .clip(RoundedCornerShape(32.dp)).background(DesignTokens.Surface).testTag("search-field"))
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).fillMaxHeight().testTag("search-query").clickable(role = Role.Button) { onAction(SearchAction.OpenSearch) },
                    contentAlignment = Alignment.CenterStart) {
                    AppText(query, Modifier.padding(start = 12.dp, end = if (hasAvailableFilters) 4.dp else 12.dp).testTag("search-query-label"),
                        size = 15, line = 22, maxLines = 1)
                }
                if (hasAvailableFilters) {
                    val filterInteractions = rememberAppInteractions()
                    val filterHaptic = rememberHapticAction(HapticsController.Event.SELECTION)
                    val filterDesc = stringResource(R.string.a11y_search_filters)
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .hoverable(filterInteractions)
                            .clickable(
                                interactionSource = filterInteractions,
                                indication = null,
                                role = Role.Button,
                            ) {
                                filterHaptic()
                                onAction(SearchAction.OpenFilters)
                            }
                            .semantics {
                                contentDescription = filterDesc
                                selected = filterHighlighted
                            }
                            .testTag("search-filter-button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(filterBg)
                                .appStateLayer(filterInteractions, 15.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppIcon(AppIcon.Filter, Modifier.size(18.dp), color = filterInk)
                        }
                        if (hasActiveFilters) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 9.dp, end = 9.dp)
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(DesignTokens.Red)
                                    .testTag("search-filter-active-badge"),
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.size(32.dp).padding(end = 4.dp), contentAlignment = Alignment.Center) {
            AppIconButton(AppIcon.Voice, stringResource(R.string.a11y_voice_search),
                modifier = Modifier.wrapContentSize(unbounded = true), diameter = 40.dp) { onAction(SearchAction.VoiceSearch) }
        }
        Spacer(Modifier.width(8.dp))
    }
}

@Composable
private fun SearchList(
    page: SearchPage,
    width: Float,
    height: Float,
    listState: LazyListState,
    shortsState: LazyListState,
    onAction: (SearchAction) -> Unit,
    footer: (@Composable () -> Unit)? = null,
    subscriptions: Map<String, Boolean> = emptyMap(),
    subscriptionsPending: Set<String> = emptySet(),
    onFiltered: (String) -> Unit = {},
) {
    val viewport = rememberUpdatedState(width to height)
    val showShorts = !LocalHideShorts.current && page.shorts.isNotEmpty()
    val allTab = page.appliedFilters == null || page.appliedFilters.type == SearchResultType.All
    val musicPlaylists = remember(page.music, page.playlists) {
        val existingIds = page.playlists.mapTo(HashSet()) { it.id.removePrefix("VL") }
        page.music.filter { entry ->
            entry.kind == MusicKind.PLAYLIST &&
                (entry.playlistId ?: entry.browseId)?.removePrefix("VL")?.let { it !in existingIds } ?: true
        }
    }
    val hasPlaylists = page.playlists.isNotEmpty() || musicPlaylists.isNotEmpty()
    val musicGroups = remember(page.music) {
        page.music.filter { it.kind != MusicKind.PLAYLIST }
            .groupBy { musicSectionTitle(it.kind) }
    }
    val groupCount = listOf(page.results.isNotEmpty(), page.channels.isNotEmpty(), hasPlaylists, showShorts).count { it } + musicGroups.size
    val isGrouped = groupCount > 1
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = SearchResultsLayout.COLUMN_MAX_WIDTH.dp).fillMaxSize().testTag("search-results-list"),
            state = listState,
            contentPadding = PaddingValues(
                start = 0.dp, end = 0.dp,
                top = SearchResultsLayout.listTopInset(width).dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(SearchResultsLayout.itemSpacing(width, height).dp),
        ) {
            page.sources.filter { it.failed || it.loading }.forEach { source -> item(key = "source:${source.id}") {
                SearchSourceStatus(source, onAction)
            } }
            if (isGrouped && page.results.isNotEmpty()) {
                item(key = "videos-title") {
                    SearchGroupHeader(
                        title = stringResource(R.string.ui_videos),
                        onSeeAll = if (allTab && page.results.size > 5) ({ onAction(SearchAction.SelectResultType(SearchResultType.Videos)) }) else null,
                    )
                }
            }
            items(page.results, key = { "video:${it.id}" }, contentType = { "video" }) { result ->
                val (itemWidth, itemHeight) = viewport.value
                Box(if (LocalMotionScale.current > 0f) Modifier.animateItem() else Modifier) {
                    if (SearchResultsLayout.listLockup(itemWidth, itemHeight)) {
                        ListResultRow(result, itemWidth, itemHeight, onAction, onFiltered)
                    } else StackedResultRow(result, itemWidth, itemHeight, onAction, onFiltered)
                }
            }
            if (isGrouped && page.channels.isNotEmpty()) {
                item(key = "channels-title") {
                    SearchGroupHeader(
                        title = stringResource(SearchResultType.Channels.labelResource),
                        onSeeAll = if (allTab && page.channels.size > 3) ({ onAction(SearchAction.SelectResultType(SearchResultType.Channels)) }) else null,
                    )
                }
            }
            items(page.channels, key = { "channel:${it.id}" }, contentType = { "channel" }) { channel ->
                ChannelResultRow(channel, onAction, subscriptions, subscriptionsPending)
            }
            musicGroups.forEach { (titleRes, entries) ->
                val previewEntries = if (allTab) entries.take(5) else entries
                val seeAllTarget = if (allTab && entries.size > 5) musicSectionFilterType(entries.first().kind) else null
                item(key = "music-title:$titleRes") {
                    SearchGroupHeader(
                        title = stringResource(titleRes),
                        onSeeAll = seeAllTarget?.let { target -> { onAction(SearchAction.SelectResultType(target)) } },
                    )
                }
                items(previewEntries, key = { "music:${it.key}" }) { entry ->
                    Box(if (LocalMotionScale.current > 0f) Modifier.animateItem() else Modifier) {
                        MusicRow(entry,
                            { onAction(SearchAction.OpenMusic(entry)) }, { onAction(SearchAction.MusicMenu(entry)) },
                            Modifier.testTag("music-search-${entry.key}"))
                    }
                }
            }
            if (isGrouped && hasPlaylists) {
                item(key = "playlists-title") {
                    SearchGroupHeader(
                        title = stringResource(R.string.ui_playlists),
                        onSeeAll = if (allTab && (page.playlists.size + musicPlaylists.size) > 5) ({ onAction(SearchAction.SelectResultType(SearchResultType.Playlists)) }) else null,
                    )
                }
            }
            items(page.playlists, key = { "playlist:${it.id}" }, contentType = { "playlist" }) { playlist ->
                val (w, h) = viewport.value
                PlaylistSearchRow(playlist, w, h,
                    { onAction(SearchAction.OpenPlaylist(it)) },
                    { onAction(SearchAction.OpenChannel(it)) },
                    { onAction(SearchAction.OpenPlaylistMenu(it)) })
            }
            items(musicPlaylists, key = { "music-playlist:${it.key}" }, contentType = { "music" }) { entry ->
                Box(if (LocalMotionScale.current > 0f) Modifier.animateItem() else Modifier) {
                    MusicRow(entry,
                        { onAction(SearchAction.OpenMusic(entry)) }, { onAction(SearchAction.MusicMenu(entry)) },
                        Modifier.testTag("music-search-${entry.key}"))
                }
            }
            if (showShorts) item(key = "shorts", contentType = "shorts") {
                Column(Modifier.fillMaxWidth().testTag("search-shorts-shelf")) {
                    AppText(stringResource(SearchResultType.Shorts.labelResource), Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        size = 20, line = 28, weight = FontWeight.Bold)
                    LazyRow(Modifier.fillMaxWidth(), state = shortsState, contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(page.shorts, key = { it.id }) { short ->
                            ShortResultCard(short, onAction, onFiltered = onFiltered, modifier =
                                Modifier.width(((minOf(width, SearchResultsLayout.COLUMN_MAX_WIDTH) - 32f) / 2f).coerceAtLeast(100f).dp))
                        }
                    }
                }
            }
            if (footer != null) item(key = "pagination") { footer() }
        }
    }
}

@Composable
private fun SearchSourceStatus(source: SearchSource, onAction: (SearchAction) -> Unit) {
    val sourceLabel = if (source.id == "music") stringResource(R.string.ui_music) else "YouTube"
    Row(
        Modifier.fillMaxWidth().testTag("search-source-${source.id}").padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (source.loading) LoadingSpinner()
        AppText(if (source.loading) sourceLabel else stringResource(R.string.search_source_failed, sourceLabel), Modifier.weight(1f))
        source.retry?.let { cursor ->
            PillButton(stringResource(R.string.retry)) { onAction(SearchAction.RetrySource(cursor)) }
        }
    }
}

@Composable
private fun ListResultRow(result: SearchResult, width: Float, height: Float, onAction: (SearchAction) -> Unit,
    onFiltered: (String) -> Unit) {
    val displayTitle = rememberDeArrowTitle(result.id, result.title)
    val policy by KeywordFilters.state.collectAsState()
    if (policy.rules.blocks(displayTitle)) {
        LaunchedEffect(result.id, displayTitle, onFiltered) { onFiltered(result.id) }
        return
    }
    Row(Modifier.fillMaxWidth().heightIn(min = SearchResultsLayout.LIST_THUMBNAIL_HEIGHT.dp)
        .testTag("search-result-${result.id}").padding(horizontal = 12.dp)) {
        ResultThumbnail(result,
            Modifier.width(SearchResultsLayout.LIST_THUMBNAIL_WIDTH.dp).height(SearchResultsLayout.LIST_THUMBNAIL_HEIGHT.dp),
            radius = 12.dp, badgeInset = SearchResultsLayout.LIST_BADGE_INSET.dp, onAction)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Row(Modifier.fillMaxWidth()) {
                ResultText(result, Modifier.weight(1f), onAction, displayTitle)
                ResultMenu(result, SearchResultsLayout.menuSize(width, height).dp, onAction)
            }
            ChannelAvatar(result, Modifier, onAction)
        }
    }
}

@Composable
private fun StackedResultRow(result: SearchResult, width: Float, height: Float, onAction: (SearchAction) -> Unit,
    onFiltered: (String) -> Unit) {
    val displayTitle = rememberDeArrowTitle(result.id, result.title)
    val policy by KeywordFilters.state.collectAsState()
    if (policy.rules.blocks(displayTitle)) {
        LaunchedEffect(result.id, displayTitle, onFiltered) { onFiltered(result.id) }
        return
    }
    Column(Modifier.fillMaxWidth().testTag("search-result-${result.id}")) {
        ResultThumbnail(result,
            Modifier.fillMaxWidth().padding(horizontal = SearchResultsLayout.stackedThumbnailInset(width, height).dp)
                .height(SearchResultsLayout.stackedThumbnailHeight(width, height).dp),
            radius = SearchResultsLayout.stackedThumbnailRadius(width, height).dp,
            badgeInset = SearchResultsLayout.BADGE_INSET.dp, onAction)
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = SearchResultsLayout.DETAILS_MIN_HEIGHT.dp)
            .padding(start = SearchResultsLayout.detailsStart(width).dp, end = SearchResultsLayout.detailsEnd(width, height).dp),
            verticalAlignment = Alignment.Top) {
            ChannelAvatar(result, Modifier.padding(top = 8.dp), onAction)
            Spacer(Modifier.width(12.dp))
            ResultText(result, Modifier.weight(1f).padding(top = 8.dp), onAction, displayTitle)
            ResultMenu(result, SearchResultsLayout.stackedMenuSize(width, height).dp, onAction)
        }
    }
}

@Composable
private fun ResultThumbnail(
    result: SearchResult,
    modifier: Modifier,
    radius: Dp,
    badgeInset: Dp,
    onAction: (SearchAction) -> Unit,
) {
    Box(modifier.testTag("search-thumb-${result.id}").clip(RoundedCornerShape(radius))
        .clickable(role = Role.Button) {
            WatchProvisionalStore.put(result.toProvisional())
            onAction(SearchAction.OpenResult(result.id))
        }
        .appDescription(R.string.a11y_title_duration, result.title, result.duration)) {
        VideoArtwork(result.id, result.artwork, Modifier.fillMaxSize())
        result.progress?.let { progress ->
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0xFF909090))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(DesignTokens.Red))
            }
        }
        if (result.duration.isNotBlank()) Box(Modifier.align(Alignment.BottomEnd).padding(badgeInset).testTag("search-badge-${result.id}")
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp), contentAlignment = Alignment.Center) {
            AppText(result.duration, size = 12, line = 18, weight = FontWeight.Medium, color = Color.White)
        }
    }
}

@Composable
private fun ResultText(result: SearchResult, modifier: Modifier, onAction: (SearchAction) -> Unit, displayTitle: String) {
    Column(modifier.testTag("search-text-${result.id}").clickable(role = Role.Button) {
        WatchProvisionalStore.put(result.toProvisional())
        onAction(SearchAction.OpenResult(result.id))
    }) {
        AppText(displayTitle, Modifier.fillMaxWidth().testTag("search-title-${result.id}"),
            size = 14, line = 18, weight = FontWeight.Normal, maxLines = 2, exactLineHeight = 17.5.sp)
        Spacer(Modifier.height(3.dp))
        val byline = listOf(result.channel, viewCountLabel(result.views, result.viewCount), result.age).filter(String::isNotBlank)
        Row(Modifier.fillMaxWidth().testTag("search-byline-${result.id}"), verticalAlignment = Alignment.CenterVertically) {
            byline.forEachIndexed { index, part ->
                if (index > 0) BylineSeparator()
                BylineItem(part, modifier = if (index == 0 && byline.size > 1) Modifier.weight(1f, fill = false) else Modifier)
            }
        }
        result.badge?.let { badge ->
            Spacer(Modifier.height(4.dp))
            Box(Modifier.padding(start = 4.dp)) {
                AppText(badge, size = 12, line = 18, weight = FontWeight.Medium, color = DesignTokens.Secondary)
            }
        }
    }
}

@Composable
private fun BylineItem(text: String, modifier: Modifier = Modifier) {
    AppText(text, modifier = modifier, size = 12, line = 14, maxLines = 1, color = DesignTokens.Secondary)
    Spacer(Modifier.width(4.dp))
}

@Composable
private fun BylineSeparator() {
    AppText("•", size = 12, line = 14, color = DesignTokens.Secondary)
    Spacer(Modifier.width(4.dp))
}

@Composable
private fun SearchGroupHeader(title: String, onSeeAll: (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText(
            text = title,
            modifier = Modifier.weight(1f),
            size = 20,
            line = 28,
            weight = FontWeight.Bold,
        )
        if (onSeeAll != null) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DesignTokens.Surface)
                    .clickable(role = Role.Button, onClick = onSeeAll)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                AppText(
                    text = stringResource(R.string.search_see_all),
                    size = 13,
                    line = 16,
                    weight = FontWeight.Medium,
                    color = DesignTokens.Ink,
                )
            }
        }
    }
}

private fun musicSectionFilterType(kind: MusicKind): SearchResultType? = when (kind) {
    MusicKind.SONG -> SearchResultType.Songs
    MusicKind.VIDEO -> SearchResultType.Videos
    MusicKind.ALBUM -> SearchResultType.Albums
    MusicKind.ARTIST -> SearchResultType.Artists
    MusicKind.PLAYLIST -> SearchResultType.Playlists
    MusicKind.PODCAST -> SearchResultType.Podcasts
    MusicKind.EPISODE -> SearchResultType.Episodes
    MusicKind.GENRE,
    MusicKind.UNKNOWN -> null
}

private fun musicSectionTitle(kind: MusicKind): Int = when (kind) {
    MusicKind.SONG -> R.string.music_songs
    MusicKind.VIDEO -> R.string.home_music_videos
    MusicKind.ALBUM -> R.string.music_albums
    MusicKind.ARTIST -> R.string.music_artists
    MusicKind.PLAYLIST -> R.string.ui_playlists
    MusicKind.PODCAST -> R.string.music_podcasts
    MusicKind.EPISODE -> R.string.music_episodes
    MusicKind.GENRE,
    MusicKind.UNKNOWN -> R.string.ui_music
}

@Composable
private fun ChannelAvatar(result: SearchResult, modifier: Modifier, onAction: (SearchAction) -> Unit) {
    Box(modifier.size(40.dp).clip(CircleShape).testTag("search-channel-${result.id}")
        .clickable(role = Role.Button) { onAction(SearchAction.OpenChannel(result.channelId)) }
        .appDescription(R.string.a11y_go_to_channel, result.channel)) {
        Artwork(result.avatar.orEmpty(), Modifier.fillMaxSize())
    }
}

@Composable
private fun ResultMenu(result: SearchResult, size: Dp, onAction: (SearchAction) -> Unit) {
    AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_actions_for, result.title), diameter = size) {
        onAction(SearchAction.OpenItemMenu(result.id))
    }
}

@Composable
private fun SearchSkeleton(width: Float, height: Float, type: SearchResultType = SearchResultType.All) {
    val brush = rememberShimmerBrush()
    val viewport = rememberUpdatedState(width to height)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        when (type) {
            SearchResultType.Songs,
            SearchResultType.Albums,
            SearchResultType.Artists,
            SearchResultType.Podcasts,
            SearchResultType.Episodes -> LazyColumn(
                Modifier.widthIn(max = SearchResultsLayout.COLUMN_MAX_WIDTH.dp).fillMaxSize().testTag("search-skeleton").clearAndSetSemantics {},
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(8) { index ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp).testTag("skeleton-card-$index"),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (type == SearchResultType.Artists) {
                            SkeletonCircle(48.dp, brush, Modifier.testTag("skeleton-thumb-$index"))
                        } else {
                            SkeletonBox(Modifier.size(48.dp).testTag("skeleton-thumb-$index"), SkeletonRadius.THUMB, brush)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SkeletonBox(Modifier.widthIn(max = 260.dp).fillMaxWidth(0.78f).height(15.dp).testTag("skeleton-title-$index"), SkeletonRadius.TITLE, brush)
                            SkeletonBox(Modifier.width(132.dp).height(12.dp).testTag("skeleton-byline-$index"), SkeletonRadius.SUBTITLE, brush)
                        }
                    }
                }
            }
            SearchResultType.Channels -> LazyColumn(
                Modifier.widthIn(max = SearchResultsLayout.COLUMN_MAX_WIDTH.dp).fillMaxSize().testTag("search-skeleton").clearAndSetSemantics {},
                contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
            ) {
                items(6) { index ->
                    BoxWithConstraints(Modifier.fillMaxWidth().testTag("skeleton-card-$index")) {
                        val largeText = LocalDensity.current.fontScale > 1.3f
                        val imageSlot = if (maxWidth < 300.dp || largeText) maxWidth * 0.35f else 160.dp
                        val compact = maxWidth < 300.dp && largeText
                        Column {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp)) {
                                Box(Modifier.size(width = imageSlot, height = 90.dp), contentAlignment = Alignment.Center) {
                                    SkeletonCircle(67.dp, brush, Modifier.testTag("skeleton-thumb-$index"))
                                }
                                Column(Modifier.weight(1f).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SkeletonBox(Modifier.fillMaxWidth(0.72f).height(16.dp).testTag("skeleton-title-$index"), SkeletonRadius.TITLE, brush)
                                    SkeletonBox(Modifier.width(120.dp).height(12.dp).testTag("skeleton-byline-$index"), SkeletonRadius.SUBTITLE, brush)
                                    if (!compact) SkeletonPill(88.dp, 32.dp, brush)
                                }
                            }
                            if (compact) Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                SkeletonPill(88.dp, 32.dp, brush)
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(DesignTokens.NavigationDivider))
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                }
            }
            SearchResultType.Shorts -> Column(
                Modifier.widthIn(max = SearchResultsLayout.COLUMN_MAX_WIDTH.dp).fillMaxSize().testTag("search-skeleton").clearAndSetSemantics {}
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                repeat(3) { rowIdx ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        repeat(2) { col ->
                            val index = rowIdx * 2 + col
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SkeletonBox(
                                    Modifier.fillMaxWidth().aspectRatio(9f / 16f).testTag("skeleton-card-$index"),
                                    radiusDp = 8,
                                    brush = brush,
                                )
                                SkeletonBox(Modifier.width(72.dp).height(12.dp), SkeletonRadius.SUBTITLE, brush)
                            }
                        }
                    }
                }
            }
            SearchResultType.Playlists -> LazyColumn(
                Modifier.widthIn(max = SearchResultsLayout.COLUMN_MAX_WIDTH.dp).fillMaxSize().testTag("search-skeleton").clearAndSetSemantics {},
                contentPadding = PaddingValues(top = SearchResultsLayout.listTopInset(width).dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(SearchResultsLayout.itemSpacing(width, height).dp),
            ) {
                items(6) { index ->
                    val (w, h) = viewport.value
                    val list = SearchResultsLayout.listLockup(w, h)
                    if (list) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 12.dp, end = 24.dp, bottom = 12.dp).testTag("skeleton-card-$index"),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SkeletonBox(Modifier.size(width = 200.dp, height = 118.dp).testTag("skeleton-thumb-$index"), radiusDp = 12, brush = brush)
                            Column(Modifier.weight(1f).padding(top = 5.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SkeletonBox(Modifier.fillMaxWidth(0.84f).height(16.dp).testTag("skeleton-title-$index"), SkeletonRadius.TITLE, brush)
                                SkeletonBox(Modifier.width(120.dp).height(13.dp).testTag("skeleton-byline-$index"), SkeletonRadius.SUBTITLE, brush)
                            }
                        }
                    } else {
                        val inset = if (w >= 550f) 24.dp else 12.dp
                        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp).testTag("skeleton-card-$index")) {
                            SkeletonBox(
                                Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 4.dp)
                                    .height(((minOf(w, 840f).dp - inset * 2) * (9f / 16f)) + 8.dp)
                                    .testTag("skeleton-thumb-$index"),
                                radiusDp = SkeletonRadius.CARD,
                                brush = brush,
                            )
                            Row(
                                Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, end = SearchResultsLayout.menuSize(w, h).dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                SkeletonCircle(40.dp, brush)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SkeletonBox(Modifier.fillMaxWidth(0.84f).height(16.dp).testTag("skeleton-title-$index"), SkeletonRadius.TITLE, brush)
                                    SkeletonBox(Modifier.width(120.dp).height(13.dp).testTag("skeleton-byline-$index"), SkeletonRadius.SUBTITLE, brush)
                                }
                            }
                        }
                    }
                }
            }
            SearchResultType.All, SearchResultType.Videos -> LazyColumn(
                Modifier.widthIn(max = SearchResultsLayout.COLUMN_MAX_WIDTH.dp).fillMaxSize().testTag("search-skeleton").clearAndSetSemantics {},
                contentPadding = PaddingValues(
                    start = 0.dp, end = 0.dp,
                    top = SearchResultsLayout.listTopInset(width).dp, bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(SearchResultsLayout.itemSpacing(width, height).dp),
            ) {
                items(6) { index ->
                    val (w, h) = viewport.value
                    val list = SearchResultsLayout.listLockup(w, h)
                    val thumbnailRadius = if (list) SkeletonRadius.CARD else SearchResultsLayout.stackedThumbnailRadius(w, h).toInt()
                    val thumbnail: @Composable () -> Unit = {
                        SkeletonBox(
                            Modifier
                                .width(if (list) SearchResultsLayout.LIST_THUMBNAIL_WIDTH.dp else SearchResultsLayout.stackedThumbnailWidth(w, h).dp)
                                .height(if (list) SearchResultsLayout.LIST_THUMBNAIL_HEIGHT.dp else SearchResultsLayout.stackedThumbnailHeight(w, h).dp)
                                .testTag("skeleton-thumb-$index"),
                            radiusDp = thumbnailRadius,
                            brush = brush,
                        )
                    }
                    val text: @Composable () -> Unit = {
                        Column(Modifier.fillMaxWidth()) {
                            SkeletonBox(
                                Modifier.widthIn(max = 300.dp).fillMaxWidth().height(16.dp).testTag("skeleton-title-$index"),
                                SkeletonRadius.TITLE,
                                brush,
                            )
                            Spacer(Modifier.height(8.dp))
                            SkeletonBox(
                                Modifier.width(120.dp).height(14.dp).testTag("skeleton-byline-$index"),
                                SkeletonRadius.SUBTITLE,
                                brush,
                            )
                        }
                    }
                    if (list) Row(Modifier.fillMaxWidth().testTag("skeleton-card-$index").padding(horizontal = 12.dp)) {
                        thumbnail()
                        Spacer(Modifier.width(12.dp))
                        Box(Modifier.weight(1f).padding(end = 12.dp)) { text() }
                    } else Column(Modifier.fillMaxWidth().testTag("skeleton-card-$index")) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = SearchResultsLayout.stackedThumbnailInset(w, h).dp)) { thumbnail() }
                        Row(
                            Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, end = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            SkeletonCircle(40.dp, brush)
                            Box(Modifier.weight(1f)) { text() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchMessage(tag: String, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .heightIn(min = maxHeight).padding(24.dp).testTag(tag),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            content = content)
    }
}

@Composable
private fun SearchNoResults(query: String, type: SearchResultType) {
    SearchMessage("search-empty") {
        AppText(stringResource(R.string.ui_no_results_found), size = 20, line = 28, weight = FontWeight.Bold)
        val message = when (type) {
            SearchResultType.Playlists -> R.string.ui_search_no_playlists
            SearchResultType.Shorts -> R.string.ui_search_no_shorts
            SearchResultType.Channels -> R.string.ui_search_no_channels
            else -> R.string.ui_search_no_videos
        }
        AppText(stringResource(message, query), Modifier.padding(top = 8.dp),
            size = 14, line = 20, color = DesignTokens.Secondary, align = TextAlign.Center)
    }
}

@Composable
private fun SearchFailed(onAction: (SearchAction) -> Unit) {
    SearchMessage("search-error") {
        AppText(stringResource(R.string.ui_something_went_wrong), size = 20, line = 28, weight = FontWeight.Bold)
        AppText(stringResource(R.string.ui_please_try_again), Modifier.padding(top = 8.dp, bottom = 20.dp), color = DesignTokens.Secondary)
        Box(Modifier.clip(CircleShape).background(DesignTokens.Surface)
            .clickable(role = Role.Button) { onAction(SearchAction.Retry) }
            .padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            AppText(stringResource(R.string.retry), weight = FontWeight.Medium)
        }
    }
}
