package com.hhst.youtubelite.music.presentation

import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.ui.components.SwipeTabContent
import com.hhst.youtubelite.ui.components.SwipeTabsState
import com.hhst.youtubelite.ui.components.rememberSwipeTabsState
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.core.HapticsController
import com.hhst.youtubelite.home.presentation.LoadingSpinner
import com.hhst.youtubelite.home.presentation.PillButton
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.ui.components.MainNavigationBar
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.design.*
import androidx.compose.ui.platform.LocalLayoutDirection
import com.hhst.youtubelite.ui.appPageTransition

@Composable
fun MusicScreen(
    state: MusicState,
    signedIn: Boolean,
    onTab: (MusicTab) -> Unit,
    onNavigate: (MainTab) -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onRefresh: () -> Unit,
    onFilter: (String) -> Unit,
    onMore: (Int?) -> Unit,
    onOpen: (MusicEntry) -> Unit,
    onBrowse: (MusicRequest) -> Unit,
    onMenu: (MusicEntry) -> Unit,
    onPlay: (List<MusicEntry>, Boolean) -> Unit,
    onCommand: (MusicCommand) -> Unit,
    onCast: () -> Unit = {},
    onClearFilter: () -> Unit = { onTab(MusicTab.Home) },
    modifier: Modifier = Modifier,
    scrollToTopSignal: Int = 0,
    avatarAsset: String? = null,
) {
    AppTheme {
        val mediaSession by MediaSession.changes.collectAsState()
        val policy by KeywordFilters.state.collectAsState()
        val motionScale = LocalMotionScale.current
        val savedLists = rememberSaveableStateHolder()
        var consumedScrollSignal by remember { mutableIntStateOf(0) }
        val routeKey = state.routeKey
        val visiblePage = remember(state.page, policy) {
            val page = state.page ?: return@remember null
            if (!policy.rules.active) page
            else page.copy(
                sections = page.sections.map { section ->
                    section.copy(entries = section.entries.filterNot { it.isBlocked(policy.rules) })
                },
            )
        }
        val navigationFilters = state.navigationFilters.ifEmpty {
            if (state.tab == MusicTab.Home && state.isRootTab) state.page?.filters.orEmpty() else emptyList()
        }
        val navigationTabs = listOf(MusicTab.Explore, MusicTab.Home, MusicTab.Library).map { "tab:${it.name}" } +
            navigationFilters.map { "filter:${it.selectionId}" }
        val navigationSelected = state.filterId?.takeIf { state.tab == MusicTab.Home }?.let { "filter:$it" }
            ?: "tab:${state.tab.name}"
        val tabs = (navigationTabs + navigationSelected).distinct()
        val swipeTabs = rememberSwipeTabsState(tabs, navigationSelected)
        var activeListState by remember { mutableStateOf<LazyListState?>(null) }
        val appBar = rememberAppBarCollapseState(key = if (state.isRootTab) "music-root" else state.request)
        val pullState = rememberPullRefreshState(
            refreshing = state.loading && visiblePage != null,
            enabled = true,
            canPull = { visiblePage == null || activeListState?.canScrollBackward != true },
            onRefresh = onRefresh,
        )

        BoxWithConstraints(
            modifier
                .fillMaxSize()
                .background(DesignTokens.Background)
                .testTag("music-screen")
                .nestedScroll(appBar.connection),
        ) {
            val screenWidth = maxWidth
            val wide = screenWidth >= 600.dp
            Column(Modifier.fillMaxSize()) {
                CollapsingAppBar(appBar) {
                    Column(Modifier.fillMaxWidth().background(DesignTokens.Background)) {
                        MusicTopBar(
                            state = state,
                            pageTitle = visiblePage?.title.orEmpty(),
                            onHomeReset = {
                                if (state.depth > 0) onBack()
                                else onClearFilter()
                            },
                            onBack = onBack,
                            onSearch = onSearch,
                        )
                        if (state.isRootTab) {
                            MusicChipStrip(
                                state = state,
                                filters = navigationFilters,
                                swipeTabs = swipeTabs,
                                onTab = onTab,
                                onFilter = onFilter,
                                onClearFilter = onClearFilter,
                            )
                        }
                    }
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clipToBounds()
                        .pullRefreshGesture(pullState),
                ) {
                    val renderPage: @Composable (MusicState, Boolean) -> Unit = { state, active ->
                        val visiblePage = state.page?.let { page ->
                            if (!policy.rules.active) page else page.copy(sections = page.sections.map { section ->
                                section.copy(entries = section.entries.filterNot { it.isBlocked(policy.rules) })
                            })
                        }
                        val stage = state.stage
                        when (stage) {
                            is MusicStage.Loading -> MusicSkeleton(wide, state.tab, state.request, state.isRootTab)
                            is MusicStage.Error -> MusicRetry(onRefresh)
                            is MusicStage.Ready -> visiblePage?.let { page ->
                                savedLists.SaveableStateProvider(stage.routeKey) {
                                    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
                                    if (active && stage.routeKey == routeKey) {
                                        SideEffect { activeListState = listState }
                                        LaunchedEffect(scrollToTopSignal) {
                                            if (scrollToTopSignal > consumedScrollSignal) {
                                                consumedScrollSignal = scrollToTopSignal
                                                listState.animateScrollToItem(0)
                                            }
                                        }
                                    }
                                    MusicFeed(
                                        state = state,
                                        page = page,
                                        listState = listState,
                                        routeKey = stage.routeKey,
                                        screenWidth = screenWidth,
                                        wide = wide,
                                        motionScale = motionScale,
                                        onRefresh = onRefresh,
                                        onMore = { if (active && stage.routeKey == routeKey) onMore(it) },
                                        onOpen = onOpen,
                                        onBrowse = onBrowse,
                                        onMenu = onMenu,
                                        onPlay = onPlay,
                                        onCommand = onCommand,
                                    )
                                }
                            }
                        }
                    }
                    if (state.isRootTab) {
                        SwipeTabContent(
                            tabs = tabs, selected = navigationSelected, state = state, swipeState = swipeTabs,
                            onSelect = { target ->
                                if (target.startsWith("tab:")) {
                                    val tab = MusicTab.valueOf(target.removePrefix("tab:"))
                                    if (tab == MusicTab.Home) onClearFilter() else onTab(tab)
                                } else navigationFilters.firstOrNull { "filter:${it.selectionId}" == target }?.let { onFilter(it.selectionId) }
                            },
                            emptyState = { target ->
                                val tab = if (target.startsWith("tab:")) MusicTab.valueOf(target.removePrefix("tab:")) else MusicTab.Home
                                MusicState(tab = tab, request = MusicRequest(tab.browseId), loading = true)
                            },
                            retainContent = { current, previous ->
                                if (current.loading && current.page == null) current.copy(page = previous.page) else current
                            },
                            modifier = Modifier.fillMaxSize().graphicsLayer { translationY = pullState.offset },
                            resetKey = Triple(signedIn, policy.revision, mediaSession.generation),
                        ) { page, active -> renderPage(page, active) }
                    } else {
                        val layoutDirection = LocalLayoutDirection.current
                        AnimatedContent(
                            targetState = state,
                            contentKey = { it.stage },
                            modifier = Modifier.fillMaxSize().graphicsLayer { translationY = pullState.offset },
                            transitionSpec = {
                                appPageTransition(targetState.depth > initialState.depth, motionScale, layoutDirection)
                            }, label = "music-stage",
                        ) { page -> renderPage(page, page.stage == state.stage) }
                    }
                    PullRefreshIndicator(pullState, "music-refresh-indicator")
                }
                MainNavigationBar("music", signedIn, avatarAsset, MainTab.Music, onSelect = onNavigate)
            }
        }
    }
}

private val MusicState.routeKey: String
    get() = "$tab:${request.browseId}:${request.params}:$depth:$filterId"

private val MusicState.stage: MusicStage
    get() = when {
        page != null -> MusicStage.Ready(routeKey, depth)
        failed -> MusicStage.Error(depth, routeKey)
        else -> MusicStage.Loading(depth, routeKey)
    }

private sealed interface MusicStage {
    val depth: Int
    val routeKey: String
    data class Loading(override val depth: Int, override val routeKey: String) : MusicStage
    data class Error(override val depth: Int, override val routeKey: String) : MusicStage
    data class Ready(override val routeKey: String, override val depth: Int) : MusicStage
}

@Composable
private fun MusicTopBar(
    state: MusicState,
    pageTitle: String,
    onHomeReset: () -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(DesignTokens.TopBarHeight).testTag("music-topbar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.isRootTab) {
            Box(
                Modifier
                    .widthIn(min = 117.dp)
                    .fillMaxHeight()
                    .clickable(role = Role.Button, onClick = onHomeReset)
                    .appDescription(R.string.ui_music),
                contentAlignment = Alignment.CenterStart,
            ) {
                LitubeBrand(Modifier.padding(start = 12.dp))
            }
            Spacer(Modifier.weight(1f))
        } else {
            AppIconButton(
                icon = AppIcon.Back,
                description = stringResource(R.string.a11y_back),
                onClick = onBack,
            )
            AppText(
                text = pageTitle.ifBlank { stringResource(state.tab.label) },
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                size = 18,
                line = 24,
                weight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        AppIconButton(
            icon = AppIcon.Search,
            description = stringResource(R.string.a11y_search_youtube),
            onClick = onSearch,
        )
    }
}

@Composable
private fun MusicChipStrip(
    state: MusicState,
    filters: List<MusicCommand>,
    swipeTabs: SwipeTabsState<String>,
    onTab: (MusicTab) -> Unit,
    onFilter: (String) -> Unit,
    onClearFilter: () -> Unit,
) {
    val extraHeight = with(LocalDensity.current) { (20.sp.toDp() - 20.dp).coerceAtLeast(0.dp) }
    val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
    val allSelected = state.tab == MusicTab.Home && state.filterId == null
    val librarySelected = state.tab == MusicTab.Library && state.filterId == null
    val exploreInteractions = rememberAppInteractions()

    LazyRow(
        Modifier.fillMaxWidth().height(48.dp + extraHeight).testTag("music-chips"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        item(key = "explore", contentType = "explore") {
            val fraction = swipeTabs.fraction("tab:${MusicTab.Explore.name}")
            val exploreBg = lerpColor(DesignTokens.Surface, DesignTokens.Ink, fraction)
            val exploreInk = lerpColor(DesignTokens.Ink, DesignTokens.Background, fraction)
            Box(
                Modifier
                    .padding(end = 8.dp)
                    .size(width = 48.dp, height = 32.dp + extraHeight)
                    .clip(RoundedCornerShape(8.dp))
                    .background(exploreBg)
                    .appStateLayer(exploreInteractions, 8.dp)
                    .hoverable(exploreInteractions)
                    .clickable(
                        interactionSource = exploreInteractions,
                        indication = null,
                        role = Role.Button,
                    ) {
                        haptic()
                        onTab(MusicTab.Explore)
                    }
                    .testTag("music-explore-button")
                    .appDescription(R.string.a11y_explore),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(AppIcon.Explore, color = exploreInk)
            }
        }
        item(key = "all", contentType = "chip") {
            MusicFilterChip(
                label = stringResource(R.string.download_filter_all),
                selected = allSelected,
                enabled = true,
                selectionFraction = { swipeTabs.fraction("tab:${MusicTab.Home.name}") },
                extraHeight = extraHeight,
                onClick = {
                    haptic()
                    onClearFilter()
                },
            )
        }
        item(key = "library", contentType = "chip") {
            MusicFilterChip(
                label = stringResource(R.string.music_library),
                selected = librarySelected,
                enabled = true,
                selectionFraction = { swipeTabs.fraction("tab:${MusicTab.Library.name}") },
                extraHeight = extraHeight,
                onClick = {
                    haptic()
                    onTab(MusicTab.Library)
                },
            )
        }
        itemsIndexed(filters, key = { _, filter -> filter.selectionId }, contentType = { _, _ -> "chip" }) { _, filter ->
            MusicFilterChip(
                label = filter.title,
                selected = state.tab == MusicTab.Home && state.filterId == filter.selectionId,
                enabled = true,
                selectionFraction = { swipeTabs.fraction("filter:${filter.selectionId}") },
                extraHeight = extraHeight,
                onClick = {
                    haptic()
                    if (state.tab == MusicTab.Home && state.filterId == filter.selectionId) onClearFilter() else onFilter(filter.selectionId)
                },
            )
        }
    }
}

@Composable
private fun MusicFilterChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    extraHeight: Dp,
    selectionFraction: () -> Float,
    onClick: () -> Unit,
) {
    val interactions = rememberAppInteractions()
    val fraction = selectionFraction()
    val container = lerpColor(DesignTokens.Surface, DesignTokens.Ink, fraction)
    val content = lerpColor(DesignTokens.Ink, DesignTokens.Background, fraction)
    Box(
        Modifier
            .widthIn(min = 48.dp)
            .heightIn(min = 32.dp + extraHeight)
            .clip(RoundedCornerShape(8.dp))
            .background(container)
            .appStateLayer(interactions, 8.dp)
            .hoverable(interactions, enabled = enabled)
            .selectable(
                selected = selected,
                enabled = enabled,
                interactionSource = interactions,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppText(label, size = 14, line = 20, weight = FontWeight.Medium, color = content)
    }
}

@Composable
private fun MusicFeed(
    state: MusicState,
    page: MusicPage,
    listState: LazyListState,
    routeKey: String,
    screenWidth: Dp,
    wide: Boolean,
    motionScale: Float,
    onRefresh: () -> Unit,
    onMore: (Int?) -> Unit,
    onOpen: (MusicEntry) -> Unit,
    onBrowse: (MusicRequest) -> Unit,
    onMenu: (MusicEntry) -> Unit,
    onPlay: (List<MusicEntry>, Boolean) -> Unit,
    onCommand: (MusicCommand) -> Unit,
) {
    val nearBottom by remember(listState) {
        derivedStateOf {
            val layout = listState.layoutInfo
            layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 3
        }
    }
    val horizontalPrimary = page.primaryShelfIndex?.let { page.sections.getOrNull(it) }
        ?.let { !it.isInlineSection(state.depth, state.isRootTab, state.request.browseId) } == true
    val verticalCursor = page.next.takeUnless { horizontalPrimary }
    LaunchedEffect(nearBottom, verticalCursor, state.appendingPage, state.pageAppendFailed, state.loading) {
        if (nearBottom && !state.loading && verticalCursor != null && !state.appendingPage && !state.pageAppendFailed) {
            onMore(null)
        }
    }

    val coverSize = if (wide) 172 else 152
    val cardMaxWidth = (screenWidth - 48.dp).coerceAtLeast(160.dp)
    val videoCardWidth = minOf(240.dp, cardMaxWidth)

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("music-feed"),
        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
    ) {
        if (state.failed) {
            item(key = "refresh-failed", contentType = "retry") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AppText(stringResource(R.string.ui_couldn_t_refresh_try_again), Modifier.weight(1f), color = DesignTokens.Secondary)
                    PillButton(stringResource(R.string.retry), onRefresh)
                }
            }
        }
        if (page.title.isNotBlank() && (!state.isRootTab || page.artwork.isNotBlank())) {
            item(key = "header", contentType = "header") {
                Box(itemAnim(motionScale).padding(bottom = 20.dp)) {
                    MusicHeader(page, state.commandPending, state.playbackPending, state.pendingCommandKey, onPlay = { onPlay(page.entries, it) }, onBrowse = onBrowse, onCommand = onCommand)
                }
            }
        }
        itemsIndexed(page.messages, key = { index, message -> "msg:$index:$message" }, contentType = { _, _ -> "message" }) { _, message ->
            AppText(message, itemAnim(motionScale).padding(horizontal = 16.dp, vertical = 6.dp), color = DesignTokens.Secondary)
        }
        if (page.entries.isEmpty() && !state.loading && page.messages.isEmpty()) {
            item(key = "empty", contentType = "empty") {
                AppText(
                    stringResource(if (state.tab == MusicTab.Library) R.string.music_library_empty else R.string.music_empty),
                    Modifier.fillMaxWidth().padding(24.dp),
                    color = DesignTokens.Secondary,
                    align = TextAlign.Center,
                )
            }
        }
        page.sections.forEachIndexed { sectionIndex, section ->
            val isPrimaryShelf = sectionIndex == page.primaryShelfIndex
            if (section.entries.isEmpty() && section.more == null && section.next == null && (!isPrimaryShelf || page.next == null)) {
                return@forEachIndexed
            }
            if (section.title.isNotBlank()) {
                item(key = "sec-header:$sectionIndex:${section.title}", contentType = "section_header") {
                    MusicSectionHeader(
                        title = section.title,
                        onBrowseMore = section.more?.let { req -> { onBrowse(req) } },
                        modifier = itemAnim(motionScale).padding(top = if (sectionIndex == 0 && page.title.isBlank()) 4.dp else 16.dp, bottom = 12.dp),
                    )
                }
            }
            when {
                section.isGenreGrid() -> {
                    item(key = "sec-genres:$sectionIndex", contentType = "genres") {
                        LazyHorizontalGrid(
                            rows = GridCells.Fixed(4),
                            modifier = itemAnim(motionScale).height(228.dp).padding(bottom = 16.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            gridItemsIndexed(section.entries, key = { pos, e -> "${e.key}:$pos" }) { _, entry ->
                                val interactions = rememberAppInteractions()
                                val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
                                val accents = listOf(0xffa8c7fa, 0xff81c995, 0xffffd54f, 0xfff28b82, 0xffc58af9)
                                Row(
                                    Modifier
                                        .width(if (wide) 180.dp else 160.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(DesignTokens.Surface)
                                        .appStateLayer(interactions, 8.dp)
                                        .hoverable(interactions)
                                        .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
                                            haptic(); onOpen(entry)
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.width(5.dp).fillMaxHeight().background(Color(accents[Math.floorMod(entry.key.hashCode(), accents.size)])))
                                    AppText(entry.title, Modifier.padding(12.dp), maxLines = 2, weight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }
                section.isExploreTiles() -> {
                    item(key = "sec-tiles:$sectionIndex", contentType = "tiles") {
                        Column(itemAnim(motionScale).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            section.entries.chunked(2).forEach { pair ->
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    pair.forEach { entry ->
                                        val interactions = rememberAppInteractions()
                                        val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
                                        Column(
                                            Modifier
                                                .weight(1f)
                                                .heightIn(min = 84.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(DesignTokens.Surface)
                                                .appStateLayer(interactions, 14.dp)
                                                .hoverable(interactions)
                                                .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
                                                    haptic(); onOpen(entry)
                                                }
                                                .padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            AppIcon(when (entry.browseId) {
                                                "FEmusic_charts" -> AppIcon.Trending
                                                "FEmusic_new_releases" -> AppIcon.Refresh
                                                "FEmusic_podcasts" -> AppIcon.Voice
                                                else -> AppIcon.Explore
                                            })
                                            AppText(entry.title, size = 15, line = 20, weight = FontWeight.Medium)
                                        }
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
                section.isTrackListSection(state.depth, state.isRootTab, state.request.browseId) -> {
                    itemsIndexed(
                        items = section.entries,
                        key = { position, entry -> "row:$sectionIndex:${entry.entryId ?: entry.key}:$position" },
                        contentType = { _, _ -> "music_row" },
                    ) { position, entry ->
                        MusicRow(
                            entry = entry,
                            onClick = { onOpen(entry) },
                            onMenu = { onMenu(entry) },
                            modifier = itemAnim(motionScale),
                            trackNumber = (position + 1).takeIf { state.request.browseId.startsWith("MPRE") },
                        )
                    }
                }
                else -> {
                    item(key = "sec-shelf:$sectionIndex:${section.title}", contentType = "shelf") {
                        MusicShelfRow(
                            sectionKey = "$routeKey:shelf:$sectionIndex",
                            sectionIndex = sectionIndex.takeUnless { isPrimaryShelf },
                            section = if (isPrimaryShelf) section.copy(next = page.next) else section,
                            loadingPage = state.loading,
                            appending = if (isPrimaryShelf) state.appendingPage else sectionIndex in state.appendingSections,
                            failed = if (isPrimaryShelf) state.pageAppendFailed else sectionIndex in state.failedSections,
                            coverSize = coverSize,
                            videoCardWidth = videoCardWidth,
                            motionScale = motionScale,
                            onOpen = onOpen,
                            onMenu = onMenu,
                            onMore = onMore,
                            modifier = itemAnim(motionScale).padding(bottom = 20.dp),
                        )
                    }
                }
            }
            if (section.next != null && section.isInlineSection(state.depth, state.isRootTab, state.request.browseId)) {
                item(key = "section-footer:$sectionIndex", contentType = "shelf_footer") {
                    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                        if (sectionIndex in state.appendingSections) LoadingSpinner()
                        else PillButton(stringResource(if (sectionIndex in state.failedSections) R.string.retry else R.string.load_more)) {
                            onMore(sectionIndex)
                        }
                    }
                }
            }
        }
        if (verticalCursor != null) {
            item(key = "page-footer", contentType = "footer") {
                when {
                    state.appendingPage -> Box(
                        Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) { LoadingSpinner() }
                    state.pageAppendFailed -> Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AppText(stringResource(R.string.ui_something_went_wrong_tap_to_retry), Modifier.weight(1f), color = DesignTokens.Secondary)
                        PillButton(stringResource(R.string.retry)) { onMore(null) }
                    }
                    else -> Spacer(Modifier.height(1.dp))
                }
            }
        }
    }
}

private fun MusicSection.isTrackListSection(depth: Int, isRootTab: Boolean, browseId: String): Boolean {
    if (entries.isEmpty()) return false
    if (title.isBlank() && (depth > 0 || !isRootTab)) return true
    if ((browseId.startsWith("MPRE") || browseId.startsWith("VL") || browseId.startsWith("MPSP") || browseId.startsWith("local:")) &&
        entries.all { it.videoId != null }) return true
    return false
}

private fun MusicSection.isGenreGrid() = entries.isNotEmpty() && entries.all { it.kind == MusicKind.GENRE }

private fun MusicSection.isExploreTiles() = entries.isNotEmpty() && entries.all {
    it.kind == MusicKind.UNKNOWN && it.artwork.isBlank() && it.videoId == null
}

private fun MusicSection.isInlineSection(depth: Int, isRootTab: Boolean, browseId: String) =
    isTrackListSection(depth, isRootTab, browseId) || isGenreGrid() || isExploreTiles()

@Composable
private fun MusicSectionHeader(
    title: String,
    onBrowseMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
    Row(
        modifier
            .fillMaxWidth()
            .then(
                if (onBrowseMore != null) {
                    Modifier
                        .appStateLayer(interactions, 8.dp)
                        .hoverable(interactions)
                        .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
                            haptic()
                            onBrowseMore()
                        }
                } else Modifier,
            )
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText(title, Modifier.weight(1f), size = 20, line = 26, weight = FontWeight.Bold, maxLines = 2)
        if (onBrowseMore != null) {
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = stringResource(R.string.music_more),
                tint = DesignTokens.Secondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun MusicShelfRow(
    sectionKey: String,
    sectionIndex: Int?,
    section: MusicSection,
    loadingPage: Boolean,
    appending: Boolean,
    failed: Boolean,
    coverSize: Int,
    videoCardWidth: Dp,
    motionScale: Float,
    onOpen: (MusicEntry) -> Unit,
    onMenu: (MusicEntry) -> Unit,
    onMore: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowState = rememberSaveable(sectionKey, saver = LazyListState.Saver) { LazyListState() }
    val nearEnd by remember(rowState) {
        derivedStateOf {
            val layout = rowState.layoutInfo
            layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearEnd, section.next, appending, failed, loadingPage) {
        if (nearEnd && !loadingPage && section.next != null && !appending && !failed) {
            onMore(sectionIndex)
        }
    }
    LazyRow(
        state = rowState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(
            items = section.entries,
            key = { pos, entry -> "${entry.entryId ?: entry.key}:$pos" },
            contentType = { _, entry -> entry.kind },
        ) { _, entry ->
            MusicCard(
                entry = entry,
                onClick = { onOpen(entry) },
                onMenu = { onMenu(entry) },
                coverSize = coverSize,
                videoWidth = videoCardWidth,
                modifier = if (motionScale > 0f) Modifier.animateItem() else Modifier,
            )
        }
        if (section.next != null) {
            when {
                appending -> item(key = "shelf-loading", contentType = "spinner") {
                    Box(Modifier.height(coverSize.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                        LoadingSpinner()
                    }
                }
                failed -> item(key = "shelf-retry", contentType = "retry") {
                    Box(Modifier.height(coverSize.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                        PillButton(stringResource(R.string.retry)) { onMore(sectionIndex) }
                    }
                }
                section.entries.isEmpty() -> item(key = "shelf-more", contentType = "more") {
                    PillButton(stringResource(R.string.load_more)) { onMore(sectionIndex) }
                }
            }
        }
    }
}

private val MusicTab.label
    get() = when (this) {
        MusicTab.Home -> R.string.ui_music
        MusicTab.Explore -> R.string.a11y_explore
        MusicTab.Library -> R.string.music_library
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MusicHeader(
    page: MusicPage,
    commandPending: Boolean,
    playbackPending: Boolean,
    pendingCommandKey: String?,
    onPlay: (Boolean) -> Unit,
    onBrowse: (MusicRequest) -> Unit,
    onCommand: (MusicCommand) -> Unit,
) {
    val isCollection = page.artwork.isNotBlank()
    val commands = filterMusicCommands(page.commands)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = if (isCollection) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (isCollection) Artwork(page.artwork, Modifier.size(200.dp).clip(RoundedCornerShape(12.dp)))
        AppText(page.title, size = 22, line = 28, weight = FontWeight.Bold,
            align = if (isCollection) TextAlign.Center else TextAlign.Start)
        if (page.headerArtists.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, if (isCollection) Alignment.CenterHorizontally else Alignment.Start),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                page.headerArtists.forEachIndexed { index, artist ->
                    if (index > 0) AppText("·", Modifier.padding(vertical = 2.dp), size = 15, line = 20, color = DesignTokens.Secondary)
                    val id = artist.id
                    AppText(
                        artist.title,
                        modifier = if (!id.isNullOrBlank()) {
                            Modifier.clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button) { onBrowse(MusicRequest(id)) }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        } else Modifier.padding(vertical = 2.dp),
                        size = 15,
                        line = 20,
                        weight = FontWeight.Medium,
                        color = DesignTokens.Ink,
                        maxLines = 1,
                    )
                }
            }
        }
        if (page.subtitle.isNotBlank()) AppText(page.subtitle, color = DesignTokens.Secondary,
            align = if (isCollection) TextAlign.Center else TextAlign.Start)
        if (page.description.isNotBlank()) AppText(page.description, Modifier.widthIn(max = 480.dp), color = DesignTokens.Secondary, maxLines = 4)
        if (page.entries.any { it.videoId != null && it.available }) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIconButton(AppIcon.Shuffle, stringResource(R.string.music_shuffle), background = DesignTokens.Surface, enabled = !playbackPending, onClick = { onPlay(true) })
                AppIconButton(
                    AppIcon.Play, stringResource(R.string.music_play),
                    diameter = 56.dp,
                    background = DesignTokens.Ink,
                    color = DesignTokens.Background,
                    enabled = !playbackPending,
                    onClick = { onPlay(false) },
                )
            }
        }
        if (commandPending || playbackPending) LinearProgressIndicator(Modifier.widthIn(max = 480.dp).fillMaxWidth(), color = DesignTokens.Ink)
        if (commands.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, if (isCollection) Alignment.CenterHorizontally else Alignment.Start),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                commands.forEach { command ->
                    val thisCommandPending = pendingCommandKey == command.key
                    Row(
                        Modifier.clip(CircleShape)
                            .background(DesignTokens.Surface)
                            .clickable(enabled = !commandPending, role = Role.Button) { onCommand(command) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (thisCommandPending) ActionProgress(Modifier.size(15.dp))
                        AppText(
                            command.title,
                            weight = FontWeight.Medium,
                            color = if (commandPending && !thisCommandPending) DesignTokens.Secondary else DesignTokens.Ink,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

internal fun deduplicateSubscribeCommands(
    commands: List<MusicCommand>,
    subscribeLabels: Set<String> = setOf("subscribe", "subscribed"),
    unsubscribeLabels: Set<String> = setOf("unsubscribe"),
): List<MusicCommand> {
    val nonBlank = commands.filter { it.title.isNotBlank() }
    val subGroup = nonBlank.filter { cmd ->
        val t = cmd.title.trim().lowercase()
        t in subscribeLabels || t in unsubscribeLabels
    }
    if (subGroup.size <= 1) return nonBlank
    val keep = subGroup.firstOrNull { it.selected }
        ?: subGroup.firstOrNull { it.title.trim().lowercase() !in unsubscribeLabels }
        ?: subGroup.first()
    return nonBlank.filter { cmd -> cmd !in subGroup || cmd === keep }
}

@Composable
internal fun filterMusicCommands(commands: List<MusicCommand>): List<MusicCommand> {
    val subLabels = setOf(
        "subscribe",
        "subscribed",
        stringResource(R.string.subscribe).trim().lowercase(),
        stringResource(R.string.subscribed).trim().lowercase(),
    )
    val unsubLabels = setOf(
        "unsubscribe",
        stringResource(R.string.unsubscribe).trim().lowercase(),
    )
    return deduplicateSubscribeCommands(commands, subLabels, unsubLabels)
}

@Composable
fun MusicCard(
    entry: MusicEntry,
    onClick: () -> Unit,
    onMenu: (() -> Unit)?,
    coverSize: Int = 160,
    videoWidth: Dp = 240.dp,
    modifier: Modifier = Modifier,
) {
    val isVideo = entry.kind == MusicKind.VIDEO
    val cardWidth = if (isVideo) videoWidth else coverSize.dp
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
    val cornerShape = if (entry.kind == MusicKind.ARTIST) CircleShape else RoundedCornerShape(12.dp)
    val stateRadius = if (entry.kind == MusicKind.ARTIST) 16.dp else 12.dp

    Column(
        modifier
            .width(cardWidth)
            .clip(RoundedCornerShape(12.dp))
            .appStateLayer(interactions, stateRadius)
            .hoverable(interactions)
            .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
                haptic()
                onClick()
            }
            .padding(4.dp),
    ) {
        Box {
            Artwork(entry.artwork, Modifier.fillMaxWidth().aspectRatio(if (isVideo) 16f / 9f else 1f).clip(cornerShape))
            if (!entry.available) {
                Box(Modifier.matchParentSize().clip(cornerShape).background(DesignTokens.Scrim), contentAlignment = Alignment.Center) {
                    AppIcon(AppIcon.Block, color = Color.White)
                }
            }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                AppText(entry.title, weight = FontWeight.Medium, maxLines = 2)
                AppText(entry.subtitle.ifBlank { entry.artists.joinToString { it.title } }, color = DesignTokens.Secondary, maxLines = 2)
            }
            if (onMenu != null) {
                AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_options), diameter = 40.dp, onClick = onMenu)
            }
        }
    }
}

@Composable
fun MusicRow(
    entry: MusicEntry,
    onClick: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
    trackNumber: Int? = null,
) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
    val coverShape = if (entry.kind == MusicKind.ARTIST) CircleShape else RoundedCornerShape(8.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .appStateLayer(interactions, 8.dp)
            .hoverable(interactions)
            .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
                haptic()
                onClick()
            }
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (trackNumber != null) {
            AppText(trackNumber.toString(), Modifier.width(24.dp), color = DesignTokens.Secondary, align = TextAlign.Center)
        } else {
            Box(Modifier.size(48.dp)) {
                Artwork(entry.artwork, Modifier.fillMaxSize().clip(coverShape))
                if (!entry.available) {
                    Box(Modifier.matchParentSize().clip(coverShape).background(DesignTokens.Scrim), contentAlignment = Alignment.Center) {
                        AppIcon(AppIcon.Block, Modifier.size(18.dp), color = Color.White)
                    }
                }
            }
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppText(
                    entry.title,
                    modifier = Modifier.weight(1f, fill = false),
                    weight = FontWeight.Medium,
                    maxLines = 2,
                    color = if (entry.available) DesignTokens.Ink else DesignTokens.Secondary,
                )
                if (entry.explicit) {
                    Box(
                        Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(DesignTokens.Surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText("E", size = 10, line = 12, weight = FontWeight.Bold, color = DesignTokens.Secondary)
                    }
                }
            }
            val cleanedSub = entry.subtitle.trim().trimStart('•', '·', ' ').trimEnd('•', '·', ' ').trim()
            val artistNames = entry.artists.joinToString { it.title }.trim()
            val sub = when {
                cleanedSub.isBlank() -> artistNames
                artistNames.isBlank() -> cleanedSub
                entry.artists.any { cleanedSub.contains(it.title, ignoreCase = true) } -> cleanedSub
                else -> "$artistNames • $cleanedSub"
            }
            if (sub.isNotBlank()) AppText(sub, color = DesignTokens.Secondary, maxLines = 1)
        }
        entry.durationSeconds?.let { seconds ->
            AppText("%d:%02d".format(seconds / 60, seconds % 60), color = DesignTokens.Secondary)
        }
        AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_options), diameter = 40.dp, onClick = onMenu)
    }
}

@Composable
private fun MusicRetry(retry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("music-error"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AppText(stringResource(R.string.ui_something_went_wrong), size = 20, line = 28, weight = FontWeight.Bold)
        AppText(stringResource(R.string.music_load_failed), Modifier.padding(top = 8.dp, bottom = 20.dp), color = DesignTokens.Secondary)
        PillButton(stringResource(R.string.retry), retry)
    }
}

@Composable
private fun MusicSkeleton(wide: Boolean, tab: MusicTab, request: MusicRequest, isRootTab: Boolean) {
    val brush = rememberShimmerBrush()
    val browseId = request.browseId
    val rootModifier = Modifier.fillMaxSize().testTag("music-skeleton").clearAndSetSemantics {}
        .padding(horizontal = 16.dp, vertical = 12.dp)
    val isAlbum = browseId.startsWith("MPRE")
    when {
        !isRootTab && (browseId.startsWith("UC") || browseId.startsWith("MPLA")) -> {
            Column(rootModifier, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SkeletonCircle(140.dp, brush)
                    SkeletonBox(Modifier.width(180.dp).height(20.dp), SkeletonRadius.TITLE, brush)
                    SkeletonBox(Modifier.width(116.dp).height(14.dp), SkeletonRadius.SUBTITLE, brush)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SkeletonPill(96.dp, 36.dp, brush)
                        SkeletonPill(96.dp, 36.dp, brush)
                    }
                }
                SkeletonBox(Modifier.width(120.dp).height(18.dp), SkeletonRadius.TITLE, brush)
                repeat(5) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        SkeletonBox(Modifier.size(48.dp), SkeletonRadius.THUMB, brush)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SkeletonTextLine(0.75f, 14.dp, SkeletonRadius.SUBTITLE, brush)
                            SkeletonTextLine(0.45f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                        }
                        SkeletonBox(Modifier.width(34.dp).height(12.dp), SkeletonRadius.SUBTITLE, brush)
                    }
                }
            }
        }
        !isRootTab -> {
            Column(rootModifier, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SkeletonBox(Modifier.size(200.dp), SkeletonRadius.CARD, brush)
                    SkeletonBox(Modifier.width(210.dp).height(20.dp), SkeletonRadius.TITLE, brush)
                    SkeletonBox(Modifier.width(140.dp).height(14.dp), SkeletonRadius.SUBTITLE, brush)
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        SkeletonCircle(48.dp, brush)
                        SkeletonCircle(56.dp, brush)
                    }
                }
                repeat(6) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (isAlbum) {
                            SkeletonBox(Modifier.size(width = 24.dp, height = 16.dp), SkeletonRadius.SUBTITLE, brush)
                        } else {
                            SkeletonBox(Modifier.size(48.dp), SkeletonRadius.THUMB, brush)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SkeletonTextLine(0.72f, 14.dp, SkeletonRadius.SUBTITLE, brush)
                            SkeletonTextLine(0.46f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                        }
                        SkeletonBox(Modifier.width(34.dp).height(12.dp), SkeletonRadius.SUBTITLE, brush)
                        Spacer(Modifier.width(24.dp))
                    }
                }
            }
        }
        tab == MusicTab.Explore -> {
            val cardSize = if (wide) 172.dp else 152.dp
            Column(
                Modifier.fillMaxSize().testTag("music-skeleton").clearAndSetSemantics {}.padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(2) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SkeletonBox(Modifier.weight(1f).height(84.dp), SkeletonRadius.CARD, brush)
                            SkeletonBox(Modifier.weight(1f).height(84.dp), SkeletonRadius.CARD, brush)
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SkeletonBox(Modifier.padding(horizontal = 16.dp).width(150.dp).height(20.dp), SkeletonRadius.TITLE, brush)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(4) {
                            Column(Modifier.height(228.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                repeat(4) {
                                    SkeletonBox(Modifier.width(148.dp).height(48.dp), SkeletonRadius.THUMB, brush)
                                }
                            }
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SkeletonBox(Modifier.padding(horizontal = 16.dp).width(140.dp).height(20.dp), SkeletonRadius.TITLE, brush)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(4) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SkeletonBox(Modifier.size(cardSize), SkeletonRadius.CARD, brush)
                                SkeletonBox(Modifier.width(cardSize * 0.85f).height(14.dp), SkeletonRadius.SUBTITLE, brush)
                                SkeletonBox(Modifier.width(cardSize * 0.6f).height(12.dp), SkeletonRadius.SUBTITLE, brush)
                            }
                        }
                    }
                }
            }
        }
        tab == MusicTab.Library -> {
            Column(rootModifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(8) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SkeletonBox(Modifier.size(48.dp), SkeletonRadius.THUMB, brush)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SkeletonTextLine(0.72f, 14.dp, SkeletonRadius.SUBTITLE, brush)
                            SkeletonTextLine(0.46f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                        }
                        Spacer(Modifier.width(24.dp))
                    }
                }
            }
        }
        else -> {
            Column(
                Modifier.fillMaxSize().testTag("music-skeleton").clearAndSetSemantics {}.padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                val cardSize = if (wide) 172.dp else 152.dp
                repeat(3) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SkeletonBox(Modifier.padding(horizontal = 16.dp).width(140.dp).height(20.dp), SkeletonRadius.TITLE, brush)
                        LazyRow(
                            Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(5) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SkeletonBox(Modifier.size(cardSize), SkeletonRadius.CARD, brush)
                                    SkeletonBox(Modifier.width(cardSize * 0.85f).height(14.dp), SkeletonRadius.SUBTITLE, brush)
                                    SkeletonBox(Modifier.width(cardSize * 0.6f).height(12.dp), SkeletonRadius.SUBTITLE, brush)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyItemScope.itemAnim(motionScale: Float): Modifier =
    if (motionScale > 0f) Modifier.animateItem() else Modifier
