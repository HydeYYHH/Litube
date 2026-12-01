package com.hhst.youtubelite.channel.presentation
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.channel.domain.ChannelAction
import com.hhst.youtubelite.channel.domain.ChannelContent
import com.hhst.youtubelite.channel.domain.ChannelDestination
import com.hhst.youtubelite.channel.domain.ChannelHomeShelf
import com.hhst.youtubelite.channel.domain.ChannelLayout
import com.hhst.youtubelite.channel.domain.ChannelOverlay
import com.hhst.youtubelite.channel.domain.ChannelPage
import com.hhst.youtubelite.channel.domain.ChannelPlaylistSort
import com.hhst.youtubelite.channel.domain.ChannelProfile
import com.hhst.youtubelite.channel.domain.ChannelSection
import com.hhst.youtubelite.channel.domain.ChannelTab
import com.hhst.youtubelite.channel.domain.ChannelUiState
import com.hhst.youtubelite.channel.domain.ChannelVideo
import com.hhst.youtubelite.dearrow.VideoArtwork
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.dearrow.rememberDeArrowTitle
import com.hhst.youtubelite.home.domain.AppendState
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import com.hhst.youtubelite.playlist.presentation.ChannelPlaylistRow
import com.hhst.youtubelite.playlist.presentation.PlaylistShareSheet
import com.hhst.youtubelite.post.presentation.PostCardInteractions
import com.hhst.youtubelite.ui.design.*
import com.hhst.youtubelite.ui.design.ActionProgress
import com.hhst.youtubelite.ui.design.Artwork
import com.hhst.youtubelite.ui.design.CollapsingAppBar
import com.hhst.youtubelite.ui.design.appDescription
import com.hhst.youtubelite.ui.design.labelResource
import com.hhst.youtubelite.ui.design.rememberAppBarCollapseState
import com.hhst.youtubelite.ui.design.rememberSubscriptionAction
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import com.hhst.youtubelite.ui.components.MainNavigationBar
import com.hhst.youtubelite.ui.components.SwipeTabs

private val SubscribeForeground = Color(0xFFF1F1F1)

private val ChannelLink = Color(0xFF065FD4)

@Composable
fun ChannelScreen(
    state: ChannelUiState,
    onAction: (ChannelAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    postInteractions: PostCardInteractions? = null,
) {
    val appBar = rememberAppBarCollapseState(state.channelId, enabled = state.overlay == ChannelOverlay.None && state.content is ChannelContent.Ready)
    AppTheme {
        val hideShorts = LocalHideShorts.current
        LaunchedEffect(hideShorts, state.selectedTab) {
            if (hideShorts && state.selectedTab == ChannelTab.Shorts) onAction(ChannelAction.SelectTab(ChannelTab.Home))
        }
        BoxWithConstraints(modifier.fillMaxSize().nestedScroll(appBar.connection).background(DesignTokens.Background).testTag("channel-page")) {
            val width = maxWidth.value
            val height = maxHeight.value
            val homeState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
            val videosState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
            val searchState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
            val aboutScroll = rememberScrollState()
            val playlistsState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
            val shortsState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
            val liveState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
            val postsState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
            val postState = rememberSaveableStateHolder()
            val tabBarState = rememberChannelTabBarState()
            fun listFor(tab: ChannelTab) = when (tab) {
                ChannelTab.Search -> searchState
                ChannelTab.Home -> homeState
                ChannelTab.Playlists -> playlistsState
                ChannelTab.Shorts -> shortsState
                ChannelTab.Live -> liveState
                ChannelTab.Posts -> postsState
                else -> videosState
            }
            var previousTab by rememberSaveable { mutableStateOf(state.selectedTab) }
            // A tab keeps its index/offset once visited; only a first visit inherits the outgoing tab's header collapse. Channel is fixed per activity, so these sets never leak.
            val visitedTabs = rememberSaveable(
                saver = listSaver<MutableList<ChannelTab>, ChannelTab>(
                    save = { it.toList() }, restore = { it.toMutableList() }),
            ) { mutableStateListOf<ChannelTab>() }
            LaunchedEffect(state.selectedTab, state.content is ChannelContent.Ready) {
                if (state.content !is ChannelContent.Ready || state.selectedTab == previousTab) return@LaunchedEffect
                val source = listFor(previousTab)
                val target = listFor(state.selectedTab)
                val firstVisit = state.selectedTab !in visitedTabs
                visitedTabs.add(previousTab)
                visitedTabs.add(state.selectedTab)
                previousTab = state.selectedTab
                if (firstVisit && target.firstVisibleItemIndex == 0) {
                    if (source.firstVisibleItemIndex > 0) target.scrollToItem(1)
                    else if (target.firstVisibleItemScrollOffset == 0) {
                        target.scrollToItem(0, source.firstVisibleItemScrollOffset)
                    }
                }
            }
            Column(Modifier.fillMaxSize().then(if (state.overlay != ChannelOverlay.None) Modifier.clearAndSetSemantics {} else Modifier)) {
                CollapsingAppBar(appBar) {
                    ChannelTopBar(state, onBack, onAction)

                }
                CompositionLocalProvider(LocalChannelTabBarState provides tabBarState) {
                    SwipeTabs(
                        tabs = ChannelTab.entries.filterNot { hideShorts && it == ChannelTab.Shorts },
                        selected = state.selectedTab,
                        onSelect = { onAction(ChannelAction.SelectTab(it)) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        enabled = state.overlay == ChannelOverlay.None && state.content is ChannelContent.Ready,
                    ) { tab, selectTab ->
                        val selected = state.selectedTab
                        val state = state.copy(selectedTab = tab)
                        val pageAction: (ChannelAction) -> Unit = { action ->
                            if (action is ChannelAction.SelectTab) selectTab(action.tab)
                            else if (selected == tab) onAction(action)
                        }
                        val sectionLoading = when (state.selectedTab) {
                            ChannelTab.Videos -> state.videosTab is ChannelSection.Loading
                            ChannelTab.Playlists -> state.playlists is ChannelSection.Loading
                            ChannelTab.Shorts -> state.shorts is ChannelSection.Loading
                            ChannelTab.Live -> state.live is ChannelSection.Loading
                            ChannelTab.Posts -> state.posts is ChannelSection.Loading
                            ChannelTab.Search -> state.searchResults is ChannelSection.Loading
                            else -> false
                        }
                        CompositionLocalProvider(LocalChannelTabBarState provides rememberChannelTabBarState()) {
                        RefreshableContent(value = state,
                            refreshing = state.refreshing || state.content == ChannelContent.Loading || state.content is ChannelContent.Ready && sectionLoading,
                            onRefresh = {
                                pageAction(when {
                                    state.content !is ChannelContent.Ready -> ChannelAction.Retry
                                    state.selectedTab == ChannelTab.Home -> ChannelAction.Retry
                                    state.selectedTab == ChannelTab.Search -> if (state.searchResults != null && state.submittedQuery.isNotBlank())
                                        ChannelAction.RetrySearch else ChannelAction.Retry
                                    else -> ChannelAction.RetrySection(state.selectedTab)
                                })
                            }, modifier = Modifier.fillMaxSize().then(if (tab == selected) Modifier else Modifier.clearAndSetSemantics {}),
                            enabled = state.overlay == ChannelOverlay.None,
                            contentKey = listOf(state.channelId, state.selectedTab, state.submittedQuery, state.shortsSort, state.liveSort, state.playlistSort),
                            tag = "channel-refresh",
                            retainContentInState = state.refreshing,
                            canPull = { !listFor(state.selectedTab).canScrollBackward }) { state ->
                            when (val content = state.content) {
                                ChannelContent.Loading -> ChannelSkeleton(width)
                                ChannelContent.Failed -> if (state.verification != null) VerificationCard(
                                    state.verification,
                                    onVerify = { pageAction(ChannelAction.OpenVerification(state.verification!!.challengeUrl)) },
                                    onDismiss = { pageAction(ChannelAction.DismissVerification) },
                                    modifier = Modifier.testTag("channel-verification"),
                                ) else ChannelFailed(pageAction, state.filtered)
                                is ChannelContent.Ready -> when (state.selectedTab) {
                                    ChannelTab.Search -> ChannelSearchTab(content.page, width, height, searchState, state.searchQuery, state.submittedQuery, pageAction,
                                        state.searchResults, serverPlaylists = state.searchPlaylists, musicResults = state.searchMusic,
                                        canPage = state.searchNextKey != null, append = state.searchAppend, subscribePending = state.subscribePending)
                                    ChannelTab.Home -> ChannelHomeTab(content.page, width, homeState, pageAction, state.subscribePending)
                                    ChannelTab.Playlists -> ChannelPlaylistsTab(content.page, width, height, playlistsState, state.playlistSort, state.playlists, pageAction,
                                        canPage = !state.refreshing && state.playlistsNextKey != null, append = state.playlistsAppend, subscribePending = state.subscribePending)
                                    ChannelTab.Shorts -> ChannelShortsTab(content.page, state.shorts, state.shortsSort, width, shortsState, pageAction,
                                        production = state.production, canPage = !state.refreshing && state.shortsNextKey != null, append = state.shortsAppend, subscribePending = state.subscribePending)
                                    ChannelTab.Live -> ChannelLiveTab(content.page, state.live, state.liveSort, width, liveState, pageAction,
                                        canPage = !state.refreshing && state.liveNextKey != null, append = state.liveAppend, subscribePending = state.subscribePending)
                                    ChannelTab.Posts -> postState.SaveableStateProvider(state.channelId) {
                                        ChannelPostsTab(content.page, state.posts, width, postsState, state.expandedPosts, pageAction,
                                            production = state.production, canPage = !state.refreshing && state.postsNextKey != null, append = state.postsAppend, subscribePending = state.subscribePending,
                                            postInteractions = postInteractions)
                                    }
                                    else -> ChannelVideosTab(if (state.refreshing) content.page.copy(videosNextKey = null) else content.page,
                                        width, videosState, pageAction, state.videosAppend, state.videosTab, state.subscribePending)
                                }
                            }
                            state.verification?.let { challenge ->
                                VerificationBanner(challenge,
                                    onVerify = { pageAction(ChannelAction.OpenVerification(challenge.challengeUrl)) },
                                    onDismiss = { pageAction(ChannelAction.DismissVerification) },
                                    modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 12.dp, vertical = 8.dp)
                                        .testTag("channel-verification-banner"))
                            }
                        }
                        }
                    }
                }
                MainNavigationBar("channel", state.signedIn, null, selected = null) { destination ->
                    onAction(ChannelAction.SelectDestination(ChannelDestination.valueOf(destination.name)))
                }
            }
            if (state.overlay == ChannelOverlay.About && state.content is ChannelContent.Ready)
                ChannelAboutPanel(state.content.page.profile, width, height, onAction, aboutScroll)
            if (state.overlay is ChannelOverlay.PlaylistMenu) PlaylistShareSheet(
                { onAction(ChannelAction.CloseOverlay) }, { onAction(ChannelAction.SharePlaylist) })
            ChannelCommunityMenuSheets(state.overlay, onAction)
        }
    }
}

@Composable
private fun ChannelPlaylistsTab(page: ChannelPage, width: Float, height: Float, state: LazyListState,
    sort: ChannelPlaylistSort, playlists: ChannelSection<List<PlaylistSummary>>,
    onAction: (ChannelAction) -> Unit,
    canPage: Boolean = false, append: AppendState = AppendState.Idle,
    subscribePending: Boolean = false,
) {
    val viewport = rememberUpdatedState(width)
    // "Last video added" only exists when the source carries update dates; otherwise the control would present server order as a sort it cannot perform.
    val rows = (playlists as? ChannelSection.Ready)?.value.orEmpty()
    val canSortByUpdate = remember(rows) { rows.any { it.updatedDays != null } }
    val sorted = remember(rows, sort) {
        if (sort == ChannelPlaylistSort.LastVideo) rows.sortedBy { it.updatedDays ?: Int.MAX_VALUE } else rows
    }
    ObserveChannelPagination(state, canPage, append) { onAction(ChannelAction.LoadPlaylistsNext) }
    LazyColumn(Modifier.fillMaxSize().testTag("channel-playlists-list"), state = state, contentPadding = PaddingValues(bottom = 24.dp)) {
        item { ChannelHeader(page, viewport.value, onAction, subscribePending) }
        stickyHeader("channel-tabbar") { ChannelTabBar(ChannelTab.Playlists, onAction) }
        if (canSortByUpdate) item {
            val fieldHeight = maxOf(50.dp, with(LocalDensity.current) { 14.sp.toDp() } + 28.dp)
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp).horizontalScroll(rememberScrollState())) {
                SelectField("channel-playlist-sort", sort, ChannelPlaylistSort.entries, { stringResource(it.labelResource) }, 176f, fieldHeight) {
                    onAction(ChannelAction.SortPlaylists(it))
                }
                Spacer(Modifier.height(1.dp))
            }
            Spacer(Modifier.height(12.dp))
        }
        when (playlists) {
            is ChannelSection.Ready -> {
                if (rows.isEmpty()) item {
                    AppText(stringResource(R.string.ui_this_channel_has_no_playlists), Modifier.fillMaxWidth().padding(24.dp).testTag("channel-playlists-empty"), color = DesignTokens.Secondary)
                }
                items(sorted, key = { it.id }, contentType = { "playlist" }) { playlist ->
                    ChannelPlaylistRow(playlist,
                        { onAction(ChannelAction.OpenPlaylist(playlist.id)) }, { onAction(ChannelAction.OpenPlaylistMenu(playlist.id)) },
                        if (width >= 931f || width >= 550f && width <= height) 40f else 48f)
                }
            }
            ChannelSection.Empty -> item {
                AppText(stringResource(R.string.ui_this_channel_has_no_playlists), Modifier.fillMaxWidth().padding(24.dp).testTag("channel-playlists-empty"), color = DesignTokens.Secondary)
            }
            else -> item { ChannelTabStatus(ChannelTab.Playlists, playlists, onAction) }
        }
        if (canPage || append != AppendState.Idle) item(key = "channel-playlists-append") {
            Box(Modifier.fillMaxWidth().padding(16.dp).testTag("channel-playlists-append"), contentAlignment = Alignment.Center) {
                when (append) {
                    AppendState.Loading ->
                        AppText(stringResource(R.string.ui_loading), color = DesignTokens.Secondary)
                    AppendState.Failed ->
                        AppText(stringResource(R.string.ui_couldn_t_load_more_playlists_tap_to_retry),
                            Modifier.clip(RoundedCornerShape(8.dp)).clickable { onAction(ChannelAction.LoadPlaylistsNext) }.padding(8.dp),
                            color = DesignTokens.Secondary)
                    else -> if (canPage) AppText(stringResource(R.string.load_more),
                        Modifier.clickable { onAction(ChannelAction.LoadPlaylistsNext) }.padding(8.dp))
                }
            }
        }
    }
}

@Composable
private fun ChannelTabStatus(tab: ChannelTab, section: ChannelSection<*>, onAction: (ChannelAction) -> Unit) {
    val key = tab.name.lowercase()
    Box(Modifier.fillMaxWidth().heightIn(min = 240.dp).testTag("channel-$key-${if (section is ChannelSection.Failed) "failed" else "loading"}"),
        contentAlignment = if (section is ChannelSection.Failed) Alignment.Center else Alignment.TopStart) {
        if (section is ChannelSection.Failed) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AppText(stringResource(R.string.ui_couldn_t_load_this_tab), color = DesignTokens.Secondary)
                Spacer(Modifier.height(12.dp))
                Box(Modifier.clip(RoundedCornerShape(8.dp)).background(DesignTokens.Surface)
                    .clickable(role = Role.Button) { onAction(ChannelAction.RetrySection(tab)) }
                    .testTag("channel-$key-retry").padding(horizontal = 16.dp, vertical = 8.dp)) {
                    AppText(stringResource(R.string.retry), weight = FontWeight.Medium)
                }
            }
        } else ChannelSectionSkeleton(tab, Modifier.fillMaxWidth())
    }
}

@Composable
private fun ChannelTopBar(state: ChannelUiState, onBack: () -> Unit, onAction: (ChannelAction) -> Unit) {
    val title = (state.content as? ChannelContent.Ready)?.page?.profile?.name ?: ""
    Row(Modifier.fillMaxWidth().height(ChannelLayout.TOOLBAR_HEIGHT.dp).background(DesignTokens.Background)
        .testTag("channel-topbar"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(53.dp), contentAlignment = Alignment.CenterStart) {
            AppIconButton(AppIcon.Back, stringResource(R.string.a11y_close_channel_page), diameter = 48.dp) { onBack() }
        }
        AppText(title, Modifier.weight(1f).testTag("channel-title"), size = 20, line = 28,
            weight = FontWeight.Bold, maxLines = 1)
        AppIconButton(AppIcon.Search, stringResource(R.string.a11y_search_within_channel), diameter = 48.dp) {
            onAction(ChannelAction.ChannelSearch)
        }
        // The anonymous channel page offers no section menu; production hides the dead entry.
        if (!state.production) AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_channel_options), diameter = 48.dp) {
            onAction(ChannelAction.OpenSectionMenu)
        }
    }
}

private class ChannelTabBarState(val scroll: ScrollState) {
    var viewport by mutableIntStateOf(0)
    val bounds = mutableStateMapOf<ChannelTab, Pair<Int, Int>>()
    val indicatorLeft = Animatable(0f)
    val indicatorWidth = Animatable(0f)
    var indicatorPositioned = false
}

private val LocalChannelTabBarState = staticCompositionLocalOf<ChannelTabBarState?> { null }

@Composable
private fun rememberChannelTabBarState(): ChannelTabBarState {
    val scroll = rememberScrollState()
    return remember(scroll) { ChannelTabBarState(scroll) }
}

@Composable
internal fun ChannelTabBar(selected: ChannelTab, onAction: (ChannelAction) -> Unit) {
    val strip = LocalChannelTabBarState.current ?: rememberChannelTabBarState()
    val scroll = strip.scroll
    val bounds = strip.bounds
    val viewport = strip.viewport
    val motionScale = LocalMotionScale.current
    LaunchedEffect(selected, bounds[selected], viewport, motionScale) {
        val (left, right) = bounds[selected] ?: return@LaunchedEffect
        if (viewport == 0) return@LaunchedEffect
        if (!strip.indicatorPositioned || motionScale <= 0f) {
            strip.indicatorLeft.snapTo(left.toFloat())
            strip.indicatorWidth.snapTo((right - left).toFloat())
            strip.indicatorPositioned = true
        }
        coroutineScope {
            launch { strip.indicatorLeft.animateTo(left.toFloat(), tween(motionDuration(220, motionScale), easing = LinearOutSlowInEasing)) }
            launch { strip.indicatorWidth.animateTo((right - left).toFloat(), tween(motionDuration(220, motionScale), easing = LinearOutSlowInEasing)) }
            val scrollTarget = when {
                left < scroll.value -> left
                right > scroll.value + viewport -> right - viewport
                else -> null
            }
            if (scrollTarget != null) {
                if (motionScale <= 0f) scroll.scrollTo(scrollTarget)
                else scroll.animateScrollTo(scrollTarget, tween(motionDuration(220, motionScale), easing = LinearOutSlowInEasing))
            }
        }
    }
    val ink = DesignTokens.Ink
    Column(Modifier.fillMaxWidth().background(DesignTokens.Background).testTag("channel-tabbar")) {
        Box(Modifier.fillMaxWidth().height(ChannelLayout.TAB_BAR_HEIGHT.dp)
            .onSizeChanged { strip.viewport = it.width }
            .horizontalScroll(scroll).testTag("channel-tabs-row")) {
            Canvas(Modifier.matchParentSize()) {
                drawRect(ink, topLeft = Offset(strip.indicatorLeft.value, size.height - ChannelLayout.TAB_UNDERLINE_HEIGHT.dp.toPx()),
                    size = Size(strip.indicatorWidth.value, ChannelLayout.TAB_UNDERLINE_HEIGHT.dp.toPx()))
            }
            Row(Modifier.height(ChannelLayout.TAB_BAR_HEIGHT.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(ChannelLayout.TABS_START_INSET.dp))
                ChannelTab.entries.filterNot { LocalHideShorts.current && it == ChannelTab.Shorts }.forEach { tab ->
                    val isSelected = tab == selected
                    Box(Modifier.height(ChannelLayout.TAB_BAR_HEIGHT.dp)
                        .widthIn(min = ChannelLayout.TAB_MIN_WIDTH.dp)
                        .onGloballyPositioned {
                            val left = it.positionInParent().x.toInt()
                            bounds[tab] = left to left + it.size.width
                        }.testTag("channel-tab-${tab.name}").semantics { this.selected = isSelected }
                        .clickable(role = Role.Tab) { onAction(ChannelAction.SelectTab(tab)) },
                        contentAlignment = Alignment.Center) {
                        AppText(stringResource(tab.labelResource), size = 16, line = 22, weight = FontWeight.Medium, maxLines = 1,
                            color = if (isSelected) DesignTokens.Ink else DesignTokens.Secondary)
                    }
                    Spacer(Modifier.width(ChannelLayout.TABS_GAP.dp))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(ChannelLayout.TAB_BAR_BORDER.dp).background(DesignTokens.Ghost))
    }
}

@Composable
private fun ChannelHomeTab(
    page: ChannelPage,
    width: Float,
    state: LazyListState,
    onAction: (ChannelAction) -> Unit,
    subscribePending: Boolean = false,
) {
    val shelves = remember(page.homeShelves, page.videos) {
        page.homeShelves.ifEmpty {
            page.videos.filter { it.homeShelf }.takeIf { it.isNotEmpty() }
                ?.let { listOf(ChannelHomeShelf("", videos = it)) }.orEmpty()
        }
    }
    val viewport = rememberUpdatedState(width)
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().testTag("channel-home-list"),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item { ChannelHeader(page, viewport.value, onAction, subscribePending) }
        // The sampled page scrolls the tab row with the channel header and pins it once the header is gone, so tabs stay reachable at every scroll depth.
        stickyHeader("channel-tabbar") { ChannelTabBar(ChannelTab.Home, onAction) }
        if (shelves.isEmpty()) {
            item { ChannelNoVideos() }
        } else shelves.forEachIndexed { index, shelf ->
            if (shelf.title.isNotBlank() || shelf.description.isNotBlank()) item("shelf-$index") {
                Column(Modifier.padding(horizontal = ChannelLayout.PAGE_INSET.dp)) {
                    Spacer(Modifier.height(12.dp))
                    if (shelf.title.isNotBlank()) AppText(shelf.title, size = 16, line = 22, weight = FontWeight.Bold, maxLines = 1)
                    if (shelf.description.isNotBlank()) AppText(shelf.description, Modifier.padding(top = 2.dp),
                        size = 12, line = 18, color = DesignTokens.Secondary, maxLines = 1)
                    Spacer(Modifier.height(8.dp))
                }
            }
            items(shelf.videos, key = { "$index:${it.id}" }) { video ->
                Box(Modifier.padding(horizontal = ChannelLayout.LIST_ROW_INSET.dp)) {
                    ChannelVideoRow(video, ChannelLayout.menuSize(viewport.value).dp, onAction)
                }
            }
            items(shelf.playlists, key = { "$index:playlist:${it.id}" }) { playlist ->
                ChannelPlaylistRow(playlist,
                    { onAction(ChannelAction.OpenPlaylist(playlist.id)) },
                    { onAction(ChannelAction.OpenPlaylistMenu(playlist.id)) }, ChannelLayout.menuSize(viewport.value))
            }
        }
    }
}

@Composable
private fun ChannelVideosTab(
    page: ChannelPage,
    width: Float,
    state: LazyListState,
    onAction: (ChannelAction) -> Unit,
    append: AppendState = AppendState.Idle,
    videosTab: ChannelSection<Unit> = ChannelSection.Ready(Unit),
    subscribePending: Boolean = false,
) {
    val viewport = rememberUpdatedState(width)
    val canPage = page.videosNextKey != null
    val columns = ChannelLayout.gridColumns(width)
    val videoRows = remember(page.videos, columns) { page.videos.chunked(columns) }
    ObserveChannelPagination(state, canPage, append) { onAction(ChannelAction.LoadVideosNext) }
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().testTag("channel-videos-list"),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item { ChannelHeader(page, viewport.value, onAction, subscribePending) }
        stickyHeader("channel-tabbar") { ChannelTabBar(ChannelTab.Videos, onAction) }
        if (videosTab !is ChannelSection.Ready) {
            item { ChannelTabStatus(ChannelTab.Videos, videosTab, onAction) }
        } else if (page.videos.isEmpty()) {
            item { ChannelNoVideos() }
        } else {
            if (columns == 1) {
                items(page.videos, key = { it.id }, contentType = { "video" }) { video ->
                    Box(Modifier.padding(horizontal = ChannelLayout.LIST_ROW_INSET.dp)) {
                        ChannelVideoRow(video, ChannelLayout.menuSize(viewport.value).dp, onAction)
                    }
                }
            } else {
                items(
                    videoRows,
                    key = { row -> row.first().id },
                    contentType = { "video-row" },
                ) { row ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = ChannelLayout.PAGE_INSET.dp),
                        horizontalArrangement = Arrangement.spacedBy(ChannelLayout.PAGE_INSET.dp)) {
                        row.forEach { video ->
                            ChannelVideoRow(video, ChannelLayout.menuSize(viewport.value).dp, onAction, ChannelLayout.cardWidth(viewport.value))
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (canPage || append != AppendState.Idle) item {
            Box(Modifier.fillMaxWidth().padding(16.dp).testTag("channel-videos-append"), contentAlignment = Alignment.Center) {
                when (append) {
                    AppendState.Loading ->
                        AppText(stringResource(R.string.ui_loading), color = DesignTokens.Secondary)
                    AppendState.Failed ->
                        AppText(stringResource(R.string.ui_couldn_t_load_more_videos_tap_to_retry),
                            Modifier.clip(RoundedCornerShape(8.dp)).clickable { onAction(ChannelAction.LoadVideosNext) }.padding(8.dp),
                            color = DesignTokens.Secondary)
                    else -> if (canPage) AppText(stringResource(R.string.load_more),
                        Modifier.clickable { onAction(ChannelAction.LoadVideosNext) }.padding(8.dp))
                }
            }
        }
    }
}

@Composable
private fun ChannelVideoRow(
    video: ChannelVideo,
    menuDiameter: Dp,
    onAction: (ChannelAction) -> Unit,
    cellWidth: Float? = null,
) {
    val displayTitle = rememberDeArrowTitle(video.id, video.title)
    val policy by KeywordFilters.state.collectAsState()
    if (policy.rules.blocks(displayTitle)) return
    Row(Modifier
        .then(if (cellWidth != null) Modifier.width(cellWidth.dp) else Modifier.fillMaxWidth())
        .heightIn(min = ChannelLayout.VIDEO_ROW_HEIGHT.dp)
        .testTag("channel-video-${video.id}")) {
        Box(Modifier.padding(top = 12.dp).size(ChannelLayout.THUMBNAIL_WIDTH.dp, ChannelLayout.THUMBNAIL_HEIGHT.dp)
            .clip(RoundedCornerShape(ChannelLayout.THUMBNAIL_RADIUS.dp))
            .clickable(role = Role.Button) { onAction(ChannelAction.OpenVideo(video.id)) }
            .appDescription(R.string.a11y_title_duration, video.title, video.duration)
            .testTag("channel-thumb-${video.id}")) {
            VideoArtwork(video.id, video.artwork, Modifier.fillMaxSize())
            if (video.duration.isNotBlank() || video.live) Box(Modifier.align(Alignment.BottomEnd).padding(ChannelLayout.DURATION_BADGE_INSET.dp)
                .background(if (video.live) DesignTokens.Red else Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp)) {
                AppText(if (video.live) "LIVE" else video.duration, size = 12, line = 18, weight = FontWeight.Medium, color = Color.White, maxLines = 1)
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f).padding(top = 14.dp)
            .clickable(role = Role.Button) { onAction(ChannelAction.OpenVideo(video.id)) }) {
            AppText(displayTitle, Modifier.fillMaxWidth(), size = 14, line = 18, maxLines = 2, exactLineHeight = 17.sp)
            Spacer(Modifier.height(2.dp))
            if (video.age.isNotBlank() && video.views.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppText(video.views, size = 12, line = 16, maxLines = 1, color = DesignTokens.Secondary)
                    Spacer(Modifier.width(4.dp))
                    AppText("•", size = 12, line = 16, maxLines = 1, color = DesignTokens.Secondary)
                    Spacer(Modifier.width(4.dp))
                    AppText(video.age, size = 12, line = 16, maxLines = 1, color = DesignTokens.Secondary)
                }
            } else {
                AppText(listOf(video.views, video.age).filter { it.isNotBlank() }.joinToString(" • "), size = 12, line = 16, maxLines = 1, color = DesignTokens.Secondary)
            }
        }
        AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_actions_for, video.title), diameter = menuDiameter) {
            onAction(ChannelAction.OpenItemMenu(video.id))
        }
    }
}



@Composable
private fun ChannelBanner(asset: String?, width: Float) {
    if (asset != null) {
        Box(Modifier.padding(horizontal = ChannelLayout.PAGE_INSET.dp)
            .fillMaxWidth()
            .height(((width - ChannelLayout.PAGE_INSET * 2f) / ChannelLayout.BANNER_ASPECT).dp)
            .clip(RoundedCornerShape(12.dp))
            .testTag("channel-banner")) { Artwork(asset, Modifier.fillMaxSize()) }
    }
}

@Composable
private fun ChannelIdentityAvatar(asset: String, size: Float) {
    Box(Modifier.size(size.dp).clip(CircleShape).testTag("channel-avatar")) {
        Artwork(asset, Modifier.fillMaxSize())
    }
}

@Composable
private fun BylineDot(fontSize: Int) {
    AppText("•", size = fontSize, line = ChannelLayout.identityLine(fontSize.toFloat()),
        color = DesignTokens.Secondary, maxLines = 1)
}

@Composable
private fun BylineIdentity(text: String, fontSize: Int) {
    AppText(text, size = fontSize, line = ChannelLayout.identityLine(fontSize.toFloat()),
        color = DesignTokens.Secondary, maxLines = 1)
}

@Composable
internal fun ChannelHeader(page: ChannelPage, width: Float, onAction: (ChannelAction) -> Unit,
    subscribePending: Boolean = false,
) {
    val profile = page.profile
    val wide = ChannelLayout.wide(width)
    val compact = width < 600f
    Column(Modifier.fillMaxWidth().testTag("channel-header")) {
        Spacer(Modifier.height(ChannelLayout.HEADER_TOP_GAP.dp))
        ChannelBanner(profile.banner, width)
        Spacer(Modifier.height(ChannelLayout.HEADER_TOP_GAP.dp))
        Row(Modifier.padding(horizontal = ChannelLayout.PAGE_INSET.dp)) {
            Box(Modifier.padding(top = if (wide) (if (width >= 1148f) 18.dp else 15.dp) else 0.dp)) {
                ChannelIdentityAvatar(profile.avatar, ChannelLayout.avatarSize(width))
            }
            Spacer(Modifier.width(ChannelLayout.PAGE_INSET.dp))
            Column(Modifier.weight(1f).padding(top = if (!compact && !wide) 10.dp else 0.dp)) {
                ChannelIdentity(page, width)
                if (!compact) {
                    Spacer(Modifier.height(12.dp))
                    if (wide) {
                        ChannelDetails(profile, width, onAction)
                        Spacer(Modifier.height(ChannelLayout.linksSubscribeGap(width).dp))
                        ChannelSubscribe(true, onAction, profile.subscribed == true, subscribePending, profile.channelId)
                    } else ChannelDescription(profile.description, width, onAction)
                }
            }
        }
        if (compact) {
            Spacer(Modifier.height(ChannelLayout.IDENTITY_DESCRIPTION_GAP.dp))
            Column(Modifier.padding(horizontal = ChannelLayout.PAGE_INSET.dp)) {
                ChannelDetails(profile, width, onAction)
                Spacer(Modifier.height(ChannelLayout.linksSubscribeGap(width).dp))
                ChannelSubscribe(false, onAction, profile.subscribed == true, subscribePending, profile.channelId)
            }
        } else if (!wide) {
            Column(Modifier.padding(horizontal = ChannelLayout.PAGE_INSET.dp)) {
                if (profile.links.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    ChannelLinks(profile, width, onAction)
                }
                Spacer(Modifier.height(ChannelLayout.linksSubscribeGap(width).dp))
                ChannelSubscribe(false, onAction, profile.subscribed == true, subscribePending, profile.channelId)
            }
        }
        Spacer(Modifier.height(ChannelLayout.subscribeTabBarGap(width).dp))
    }
}

@Composable
private fun ChannelIdentity(page: ChannelPage, width: Float) {
    val profile = page.profile
    val fontSize = ChannelLayout.identityFontSize(width).toInt()
    Column(Modifier.fillMaxWidth().testTag("channel-identity")) {
        ChannelName(profile.name, width)
        Spacer(Modifier.height(ChannelLayout.identityNameGap(width).dp))
        val stats = listOf(profile.subscribers, profile.videoCount).filter { it.isNotBlank() }
        if (ChannelLayout.mergesIdentityRows(width)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                if (profile.handle.isNotBlank()) AppText(profile.handle, Modifier.testTag("channel-handle"), size = fontSize,
                    line = ChannelLayout.identityLine(fontSize.toFloat()), weight = FontWeight.Medium, maxLines = 1)
                stats.forEachIndexed { index, text ->
                    if (index > 0 || profile.handle.isNotBlank()) {
                        Spacer(Modifier.width(4.dp))
                        BylineDot(fontSize)
                        Spacer(Modifier.width(4.dp))
                    }
                    BylineIdentity(text, fontSize)
                }
            }
        } else {
            if (profile.handle.isNotBlank()) AppText(profile.handle, Modifier.fillMaxWidth().testTag("channel-handle"), size = fontSize,
                line = ChannelLayout.identityLine(fontSize.toFloat()), weight = FontWeight.Medium, maxLines = 1)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                stats.forEachIndexed { index, text ->
                    if (index > 0) {
                        Spacer(Modifier.width(4.dp))
                        BylineDot(fontSize)
                        Spacer(Modifier.width(4.dp))
                    }
                    BylineIdentity(text, fontSize)
                }
            }
        }
    }
}

@Composable
private fun ChannelName(name: String, width: Float) {
    val family = remember { FontFamily(Font(R.font.barlow_semicondensed, FontWeight.SemiBold)) }
    BasicText(name, Modifier.fillMaxWidth().testTag("channel-name"),
        style = DesignTokens.text(ChannelLayout.nameFontSize(width).toInt(),
            ChannelLayout.nameLineHeight(width).toInt(), FontWeight.SemiBold).copy(fontFamily = family),
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun ChannelDetails(profile: ChannelProfile, width: Float, onAction: (ChannelAction) -> Unit) {
    Column(Modifier.widthIn(max = 600.dp).fillMaxWidth()) {
        ChannelDescription(profile.description, width, onAction)
        if (profile.links.isNotEmpty()) {
            Spacer(Modifier.height(ChannelLayout.descriptionLinksGap(width).dp))
            ChannelLinks(profile, width, onAction)
        }
    }
}

@Composable
private fun ChannelDescription(description: String, width: Float, onAction: (ChannelAction) -> Unit) {
    val fontSize = ChannelLayout.identityFontSize(width).toInt()
    val lineHeight = ChannelLayout.identityLine(fontSize.toFloat())
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = DesignTokens.text(fontSize, lineHeight, color = DesignTokens.Secondary)
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("channel-description")
        .clickable(role = Role.Button) { onAction(ChannelAction.OpenFullDescription) }) {
        val limit = ChannelLayout.descriptionLines(width)
        val ink = DesignTokens.Ink
        val text = remember(description, constraints.maxWidth, style, density.fontScale, ink) {
            fun summary(end: Int) = buildAnnotatedString {
                append(description.take(end).trimEnd())
                if (end > 0) append(" ")
                withStyle(SpanStyle(fontWeight = FontWeight.Medium, color = ink)) { append("...more") }
            }
            var low = 0
            var high = description.length
            while (low < high) {
                val middle = (low + high + 1) / 2
                val result = measurer.measure(summary(middle), style, maxLines = limit,
                    constraints = Constraints(maxWidth = constraints.maxWidth))
                if (result.hasVisualOverflow) high = middle - 1 else low = middle
            }
            summary(low)
        }
        BasicText(text, style = style, maxLines = limit, overflow = TextOverflow.Clip)
    }
}

@Composable
private fun ChannelLinks(profile: ChannelProfile, width: Float, onAction: (ChannelAction) -> Unit) {
    val first = profile.links.firstOrNull() ?: return
    val fontSize = ChannelLayout.identityFontSize(width).toInt()
    val lineHeight = ChannelLayout.identityLine(fontSize.toFloat())
    Row(Modifier.fillMaxWidth().testTag("channel-links")
        .clickable(role = Role.Button) { onAction(ChannelAction.OpenFullDescription) },
        verticalAlignment = Alignment.CenterVertically) {
        AppText(first, Modifier.weight(1f, fill = false), size = fontSize, line = lineHeight, color = ChannelLink, maxLines = 1)
        val extra = profile.links.size - 1
        if (extra > 0) {
            Spacer(Modifier.width(4.dp))
            AppText(pluralStringResource(R.plurals.channel_more_links, extra, extra),
                size = fontSize, line = lineHeight, weight = FontWeight.Medium, maxLines = 1)
        }
    }
}

@Composable
private fun ChannelSubscribe(wide: Boolean, onAction: (ChannelAction) -> Unit, subscribed: Boolean = false, pending: Boolean = false, channelId: String = "") {
    val subscriptionAction = rememberSubscriptionAction(subscribed, !pending, channelId) {
        onAction(ChannelAction.Subscribe)
    }
    val foreground = if (DesignTokens.Background == Color.White) SubscribeForeground else DesignTokens.Background
    val subscribedBackground = if (DesignTokens.Background == Color.White) SubscribeForeground else DesignTokens.Surface
    Box(Modifier
        .then(if (wide) Modifier.wrapContentSize(align = Alignment.TopStart, unbounded = false) else Modifier.fillMaxWidth(1f))
        .height(ChannelLayout.SUBSCRIBE_HEIGHT.dp)
        .clip(RoundedCornerShape(ChannelLayout.SUBSCRIBE_RADIUS.dp))
        .background(if (subscribed) subscribedBackground else DesignTokens.Ink)
        .clickable(enabled = !pending, role = Role.Button) { subscriptionAction() }
        .testTag("channel-subscribe"),
        contentAlignment = Alignment.Center) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (pending) ActionProgress(color = if (subscribed) DesignTokens.Ink else foreground)
            else AppText(stringResource(if (subscribed) R.string.subscribed else R.string.subscribe), size = 14, line = 18, weight = FontWeight.Medium,
                color = if (subscribed) DesignTokens.Ink else foreground)
        }
    }
}

@Composable
private fun ChannelNoVideos() {
    Column(Modifier.fillMaxWidth().testTag("channel-empty").padding(top = 48.dp, start = 24.dp, end = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        AppText(stringResource(R.string.ui_this_channel_has_no_videos), color = DesignTokens.Secondary, align = TextAlign.Center)
    }
}

@Composable
private fun ChannelSkeleton(width: Float) {
    val brush = rememberShimmerBrush()
    val bannerHeight = ((width - ChannelLayout.PAGE_INSET * 2f) / ChannelLayout.BANNER_ASPECT).dp
    val wide = width >= 600f
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("channel-skeleton").clearAndSetSemantics {}) {
        Spacer(Modifier.height(ChannelLayout.HEADER_TOP_GAP.dp))
        SkeletonBox(
            Modifier.padding(horizontal = ChannelLayout.PAGE_INSET.dp).fillMaxWidth().height(bannerHeight),
            SkeletonRadius.CARD,
            brush,
        )
        Spacer(Modifier.height(16.dp))
        Row(Modifier.padding(horizontal = ChannelLayout.PAGE_INSET.dp), verticalAlignment = Alignment.CenterVertically) {
            SkeletonCircle(ChannelLayout.avatarSize(width).dp, brush)
            Spacer(Modifier.width(ChannelLayout.PAGE_INSET.dp))
            Column(Modifier.weight(1f)) {
                SkeletonBox(Modifier.widthIn(max = 180.dp).fillMaxWidth().height(22.dp), SkeletonRadius.TITLE, brush)
                Spacer(Modifier.height(10.dp))
                SkeletonTextLine(0.75f, 14.dp, SkeletonRadius.SUBTITLE, brush)
                Spacer(Modifier.height(6.dp))
                SkeletonTextLine(0.55f, 14.dp, SkeletonRadius.SUBTITLE, brush)
            }
        }
        Spacer(Modifier.height(14.dp))
        SkeletonPill(
            width = 120.dp,
            height = 40.dp,
            brush = brush,
            modifier = Modifier.padding(horizontal = ChannelLayout.PAGE_INSET.dp).fillMaxWidth(),
        )
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = ChannelLayout.PAGE_INSET.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(54.dp, 64.dp, 58.dp, 72.dp).forEach { tabWidth ->
                SkeletonBox(Modifier.width(tabWidth).height(16.dp), SkeletonRadius.SUBTITLE, brush)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DesignTokens.NavigationDivider))
        Spacer(Modifier.height(4.dp))
        if (wide) {
            val cols = if (width >= 900f) 3 else 2
            repeat(2) { rowIdx ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = ChannelLayout.LIST_ROW_INSET.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.GridGap),
                ) {
                    repeat(cols) { col ->
                        val index = rowIdx * cols + col
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SkeletonBox(
                                Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("skeleton-thumb-$index"),
                                ChannelLayout.THUMBNAIL_RADIUS.toInt(),
                                brush,
                            )
                            SkeletonTextLine(0.84f, 15.dp, SkeletonRadius.SUBTITLE, brush)
                            SkeletonTextLine(0.52f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                        }
                    }
                }
            }
        } else {
            repeat(4) { index ->
                Row(Modifier.height(ChannelLayout.VIDEO_ROW_HEIGHT.dp).padding(horizontal = ChannelLayout.LIST_ROW_INSET.dp)) {
                    SkeletonBox(
                        Modifier.padding(top = 12.dp)
                            .size(ChannelLayout.THUMBNAIL_WIDTH.dp, ChannelLayout.THUMBNAIL_HEIGHT.dp)
                            .testTag("skeleton-thumb-$index"),
                        ChannelLayout.THUMBNAIL_RADIUS.toInt(),
                        brush,
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f).padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SkeletonTextLine(0.84f, 15.dp, SkeletonRadius.SUBTITLE, brush)
                        SkeletonBox(Modifier.width(120.dp).height(13.dp), SkeletonRadius.SUBTITLE, brush)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelFailed(onAction: (ChannelAction) -> Unit, filtered: Boolean = false) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .heightIn(min = maxHeight).padding(24.dp).testTag("channel-error"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            AppText(stringResource(if (filtered) R.string.keyword_filter_hidden else R.string.ui_something_went_wrong), size = 20, line = 28, weight = FontWeight.Bold)
            if (filtered) return@Column
            AppText(stringResource(R.string.ui_please_try_again), Modifier.padding(top = 8.dp, bottom = 20.dp), color = DesignTokens.Secondary)
            Box(Modifier.clip(CircleShape).background(DesignTokens.Surface)
                .clickable(role = Role.Button) { onAction(ChannelAction.Retry) }
                .padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                AppText(stringResource(R.string.retry), weight = FontWeight.Medium)
            }
        }
    }
}
