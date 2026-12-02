package com.hhst.youtubelite.home.presentation

import com.hhst.youtubelite.ui.components.SwipeTabContent
import com.hhst.youtubelite.ui.components.SwipeTabsState
import com.hhst.youtubelite.ui.components.rememberSwipeTabsState
import androidx.compose.ui.graphics.lerp as lerpColor
import android.annotation.SuppressLint
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordContent
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.feedback.presentation.FeedbackReason
import com.hhst.youtubelite.feedback.presentation.FeedbackSheet
import com.hhst.youtubelite.home.domain.*
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.post.presentation.PostCardInteractions
import com.hhst.youtubelite.saves.domain.NewPlaylistDraft
import com.hhst.youtubelite.saves.domain.SavePlaylist
import com.hhst.youtubelite.saves.presentation.NewPlaylistSheet
import com.hhst.youtubelite.saves.presentation.SaveSheetLive
import com.hhst.youtubelite.saves.presentation.SaveToPlaylistSheet
import com.hhst.youtubelite.ui.components.MainNavigationBar
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.SearchRows
import com.hhst.youtubelite.ui.design.*
import com.hhst.youtubelite.ui.design.appDescription
import com.hhst.youtubelite.ui.design.labelResource
import com.hhst.youtubelite.ui.design.reasonResources
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Stateless rendering boundary; local state is limited to saved scroll/focus state. The warm collector belongs to LaunchedEffect and is cancelled on key changes or disposal; the lint follows HomeActivity's deferred setup through onResume. */
@SuppressLint("RepeatOnLifecycleWrongUsage")
@Composable
fun HomeScreen(state: HomeUiState, onAction: (HomeAction) -> Unit, modifier: Modifier = Modifier,
    searchRows: SearchRows? = null,
    onWarmCandidate: ((String) -> Unit)? = null,
    postInteractions: PostCardInteractions? = null) {
    val policy by KeywordFilters.state.collectAsState()
    val visible = remember(state, policy) {
        if (!policy.rules.active) state else {
            val feed = state.content as? HomeContent.Feed
            val items = feed?.page?.items.orEmpty().mapNotNull(KeywordContent::feed)
            val ids = items.flatMap { item ->
                if (item is FeedItem.Shorts) item.videos.map { it.id } + item.id else listOf(item.id)
            }.toSet()
            val overlay = when (val current = state.overlay) {
                is HomeOverlay.Menu -> current.takeIf { it.itemId in ids } ?: HomeOverlay.None
                is HomeOverlay.Save -> current.takeIf { it.videoId in ids } ?: HomeOverlay.None
                is HomeOverlay.Feedback -> current.takeIf { it.itemId in ids } ?: HomeOverlay.None
                else -> current
            }
            state.copy(content = feed?.copy(page = feed.page.copy(items = items)) ?: state.content, overlay = overlay)
        }
    }
    LaunchedEffect(state.overlay, visible.overlay) {
        if (visible.overlay != state.overlay) onAction(HomeAction.CloseOverlay)
    }
    key(policy.revision) {
        HomeScreenContent(visible, onAction, modifier, searchRows, onWarmCandidate, postInteractions) { id ->
            val selected = when (val overlay = visible.overlay) {
                is HomeOverlay.Menu -> overlay.itemId == id
                is HomeOverlay.Save -> overlay.videoId == id
                is HomeOverlay.Feedback -> overlay.itemId == id
                else -> false
            }
            if (selected) onAction(HomeAction.CloseOverlay)
        }
    }
}

@SuppressLint("RepeatOnLifecycleWrongUsage")
@Composable
private fun HomeScreenContent(state: HomeUiState, onAction: (HomeAction) -> Unit, modifier: Modifier,
    searchRows: SearchRows?, onWarmCandidate: ((String) -> Unit)?, postInteractions: PostCardInteractions?,
    onFiltered: (String) -> Unit) {
    AppTheme {
        val hideShorts = state.hideShorts || LocalHideShorts.current
        val swipeTabs = rememberSwipeTabsState(state.chips, state.selectedChip)
        BoxWithConstraints(modifier.fillMaxSize().background(DesignTokens.Background).testTag("home-screen")) {
            val width = maxWidth.value
            val currentWidth by rememberUpdatedState(width)
            val chipExtraHeight = with(LocalDensity.current) { (20.sp.toDp() - 20.dp).coerceAtLeast(0.dp) }
            val feedTopInset = (if (width < 528f) 98.dp else 110.dp) + chipExtraHeight
            val chromeTravel = 108f + chipExtraHeight.value
            val grids = (state.chips + state.selectedChip).distinct().associateWith { chip ->
                key(state.sessionGeneration, chip) { rememberLazyGridState() }
            }
            val grid = grids.getValue(state.selectedChip)
            var chromeHidden by rememberSaveable { mutableStateOf(false) }
            var displayedSession by rememberSaveable { mutableStateOf(state.sessionGeneration) }
            LaunchedEffect(state.sessionGeneration) {
                if (displayedSession != null && displayedSession != state.sessionGeneration) {
                    grid.scrollToItem(0)
                    chromeHidden = false
                }
                displayedSession = state.sessionGeneration
            }
            val chromeOffsetState = animateFloatAsState(if (chromeHidden) 1f else 0f,
                AppMotion.scrollResponse(LocalMotionScale.current), label = "header")
            val density = LocalDensity.current.density
            val feed = state.content as? HomeContent.Feed
            val visibleItems = remember(feed?.page?.items, hideShorts) {
                feed?.page?.items.orEmpty().filterNot { hideShorts && (it is FeedItem.Shorts || it is FeedItem.Video && it.short) }
            }
            val warmCandidate by rememberUpdatedState(onWarmCandidate)
            val homeLifecycle = LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(grid, visibleItems, state.overlay == HomeOverlay.None, onWarmCandidate != null, homeLifecycle) {
                if (onWarmCandidate == null || state.overlay != HomeOverlay.None) return@LaunchedEffect
                val candidates = visibleItems.associateBy { it.id }
                homeLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    snapshotFlow {
                        if (grid.isScrollInProgress) null else grid.layoutInfo.let { layout ->
                            layout.visibleItemsInfo.firstNotNullOfOrNull { visible ->
                                val shown = minOf(visible.offset.y + visible.size.height, layout.viewportEndOffset) -
                                    maxOf(visible.offset.y, layout.viewportStartOffset)
                                if (shown * 2 < visible.size.height) null else when (val item = candidates[visible.key]) {
                                    is FeedItem.Video -> item.takeUnless { it.live }?.id
                                    is FeedItem.Shorts -> item.videos.firstOrNull { !it.live }?.id
                                    else -> null
                                }
                            }
                        }
                    }.collectLatest { id ->
                        if (id != null) { delay(600); warmCandidate?.invoke(id) }
                    }
                }
            }
            val catalogMode = state.chips == HomeCatalog.filters
            val userRefreshing = when (val visible = state.content) {
                is HomeContent.Feed -> visible.refreshing && visible.userRefresh
                is HomeContent.Empty -> visible.refreshing && visible.userRefresh
                else -> false
            }
            val pullMotion = rememberPullRefreshState(userRefreshing,
                enabled = state.overlay == HomeOverlay.None && state.content != HomeContent.Loading,
                canPull = { feed == null || !grid.canScrollBackward }) { onAction(HomeAction.Refresh) }
            val chromeConnection = remember(pullMotion) { object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source == NestedScrollSource.UserInput && available.y > 0f) chromeHidden = false
                    return Offset.Zero
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (source == NestedScrollSource.UserInput && consumed.y < 0f && grid.canScrollBackward && pullMotion.offset == 0f)
                        chromeHidden = true
                    return Offset.Zero
                }
            } }
            LaunchedEffect(grid, feed != null) {
                if (feed == null) return@LaunchedEffect
                snapshotFlow { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }.collect { current ->
                    if (current.first == 0 && current.second == 0) chromeHidden = false
                }
            }
            val nearEnd by remember(grid) { derivedStateOf {
                val layout = grid.layoutInfo
                layout.totalItemsCount > 0 && (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 3
            } }
            LaunchedEffect(nearEnd, feed?.page?.nextKey, feed?.append, feed?.refreshing) {
                if (nearEnd && feed?.page?.nextKey != null && feed.append == AppendState.Idle && !feed.refreshing && !feed.automaticPagingPaused)
                    onAction(HomeAction.AutomaticLoadNext)
            }
            val searchOpen = state.overlay == HomeOverlay.Search
            Column(Modifier.fillMaxSize().then(if (state.overlay != HomeOverlay.None) Modifier.clearAndSetSemantics {} else Modifier)) {
                if (feed == null && state.content != HomeContent.Loading) {
                    HomeTopBar(onAction)
                    if (catalogMode) ChipStrip(state.selectedChip, state.chips, true, onAction, swipeTabs)
                }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().nestedScroll(chromeConnection)
                    .pullRefreshGesture(pullMotion)) {
                    SwipeTabContent(
                        tabs = state.chips,
                        selected = state.selectedChip,
                        state = state,
                        onSelect = { onAction(HomeAction.SelectChip(it)) },
                        emptyState = { state.copy(selectedChip = it, content = HomeContent.Loading) },
                        retainContent = { current, previous ->
                            if (current.content == HomeContent.Loading && previous.content is HomeContent.Feed)
                                current.copy(content = previous.content) else current
                        },
                        enabled = state.overlay == HomeOverlay.None && (feed != null || state.content == HomeContent.Loading || catalogMode),
                        resetKey = state.sessionGeneration,
                        swipeState = swipeTabs,
                    ) { state, active ->
                        val pageAction: (HomeAction) -> Unit = { if (active) onAction(it) }
                        val grid = grids.getValue(state.selectedChip)
                        val visibleItems = (state.content as? HomeContent.Feed)?.page?.items.orEmpty()
                            .filterNot { hideShorts && (it is FeedItem.Shorts || it is FeedItem.Video && it.short) }
                        when (val content = state.content) {
                            is HomeContent.Empty -> Box(Modifier.fillMaxSize().graphicsLayer { translationY = pullMotion.offset }) {
                                EmptyHome(content, showTools = !searchOpen && !catalogMode, wide = width >= 528,
                                    onAction = pageAction, showMessage = !catalogMode)
                            }
                            HomeContent.Failed -> Box(Modifier.fillMaxSize().graphicsLayer { translationY = pullMotion.offset }) {
                                if (state.verification != null) VerificationCard(
                                    state.verification,
                                    onVerify = { pageAction(HomeAction.Navigate(HomeNavigationRequest.OpenVerification(state.verification!!.challengeUrl))) },
                                    onDismiss = { pageAction(HomeAction.DismissVerification) },
                                    modifier = Modifier.testTag("home-verification"),
                                ) else ErrorHome(pageAction)
                            }
                            HomeContent.Loading -> Box(Modifier.fillMaxSize()) {
                                HomeSkeleton(width, feedTopInset)
                            }
                            is HomeContent.Feed -> Box(Modifier.fillMaxSize()) {
                                // Pull moves the feed rows only; the chrome stack keeps its place.
                                Column(Modifier.fillMaxSize().graphicsLayer { translationY = pullMotion.offset }) {
                                    if (content.refreshFailed) Box(Modifier.graphicsLayer { translationY = (96f + chipExtraHeight.value - chromeTravel * chromeOffsetState.value) * density }) {
                                    RetryRow(stringResource(R.string.ui_couldn_t_refresh_try_again)) { pageAction(HomeAction.Refresh) }
                                }
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(HomeLayout.columns(width)), state = grid,
                                    modifier = Modifier.fillMaxSize().testTag("home-feed"),
                                    contentPadding = PaddingValues(start = HomeLayout.outerPadding(width).dp, end = HomeLayout.outerPadding(width).dp, top = feedTopInset, bottom = 24.dp),
                                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.GridGap),
                                ) {
                                    homeCards(visibleItems, currentWidth, state.live, pageAction, postInteractions, onFiltered)
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        when (content.append) {
                                            AppendState.Loading -> Box(Modifier.fillMaxWidth().padding(top = 80.dp, bottom = 12.dp), contentAlignment = Alignment.Center) { LoadingSpinner() }
                                            AppendState.Failed -> RetryRow(stringResource(R.string.ui_something_went_wrong_tap_to_retry)) { pageAction(HomeAction.LoadNext) }
                                            AppendState.Idle -> if (content.page.nextKey != null && content.automaticPagingPaused) {
                                                Box(Modifier.fillMaxWidth().padding(vertical = 16.dp).testTag("home-load-more"), contentAlignment = Alignment.Center) {
                                                    PillButton(stringResource(R.string.load_more)) { pageAction(HomeAction.LoadNext) }
                                                }
                                            } else Spacer(Modifier.height(1.dp))
                                        }
                                    }
                                }
                                }
                            }
                        }
                    }
                    if (feed != null || state.content == HomeContent.Loading) {
                        Box(Modifier.graphicsLayer { translationY = (48f - chromeTravel * chromeOffsetState.value) * density }.background(DesignTokens.Background)) {
                            ChipStrip(state.selectedChip, state.chips, catalogMode || feed?.page?.catalog != null, onAction, swipeTabs)
                        }
                        Box(Modifier.graphicsLayer { translationY = -48f * chromeOffsetState.value * density }.background(DesignTokens.Background)) { HomeTopBar(onAction) }
                    }
                    val isFeed = state.content is HomeContent.Feed
                    PullRefreshIndicator(pullMotion, "home-refresh-indicator", anchorDpProvider = {
                        if (isFeed) 96f + chipExtraHeight.value - chromeTravel * chromeOffsetState.value else 0f
                    })
                }
                MainNavigationBar(
                    tag = "home",
                    signedIn = state.signedInPreview,
                    avatarAsset = state.avatar,
                    selected = MainTab.Home,
                    tabTagPrefix = "nav-",
                ) {
                    onAction(HomeAction.Navigate(HomeNavigationRequest.Destination(HomeDestination.valueOf(it.name))))
                }
            }
            when (val overlay = state.overlay) {
                HomeOverlay.None -> Unit
                HomeOverlay.Search -> SearchOverlay(state, onAction, searchRows)
                is HomeOverlay.Menu -> if (overlay.kind == FeedMenuKind.Mix) MixMenu(onAction, state.live) else VideoMenu(
                    onAction, overlay.kind, state.live, state.signedInPreview,
                    (state.content as? HomeContent.Feed)?.page?.items?.filterIsInstance<FeedItem.Video>()
                        ?.firstOrNull { it.id == overlay.itemId && it.feedbackGeneration == state.sessionGeneration },
                    overlay,
                )
                is HomeOverlay.Save -> if (overlay.newPlaylist) NewPlaylistSheet(
                    draft = NewPlaylistDraft(overlay.title, overlay.description),
                    onDismiss = { onAction(HomeAction.CloseOverlay) },
                    onDraftChange = { onAction(HomeAction.SaveDraftChanged(it.title, it.description)) },
                    onSubmit = { onAction(HomeAction.SubmitNewPlaylist) },
                    pending = overlay.pending,
                ) else if (overlay.live) SaveToPlaylistSheet(
                    playlists = emptyList(),
                    onDismiss = { onAction(HomeAction.CloseOverlay) },
                    onSelect = {},
                    onNewPlaylist = { onAction(HomeAction.OpenNewPlaylist) },
                    live = SaveSheetLive(
                        choices = overlay.choices,
                        failed = overlay.choicesFailed,
                        pending = overlay.pending,
                        onToggle = { onAction(HomeAction.SaveChoiceToggled(it)) },
                        onRetry = { onAction(HomeAction.SaveChoicesRetry) },
                    ),
                ) else SaveToPlaylistSheet(
                    playlists = homeSavePlaylists,
                    onDismiss = { onAction(HomeAction.CloseOverlay) },
                    onSelect = { onAction(HomeAction.SaveDestinationSelected(it)) },
                    onNewPlaylist = { onAction(HomeAction.OpenNewPlaylist) },
                )
                is HomeOverlay.Feedback -> FeedbackSheet(
                    title = stringResource(overlay.kind.labelResource),
                    reasons = overlay.kind.reasons.mapIndexed { index, reason ->
                        FeedbackReason(reason, "feedback-reason-$index", overlay.kind.reasonResources[index])
                    },
                    onDismiss = { onAction(HomeAction.CloseOverlay) },
                    onSelect = { onAction(HomeAction.FeedbackReason(it.label)) },
                )
            }
            if (feed != null) state.verification?.let { verification ->
                VerificationBanner(
                    verification,
                    onVerify = { onAction(HomeAction.Navigate(HomeNavigationRequest.OpenVerification(verification.challengeUrl))) },
                    onDismiss = { onAction(HomeAction.DismissVerification) },
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = DesignTokens.BottomBarHeight + 16.dp)
                        .testTag("home-verification-banner"),
                )
            }
        }
    }
}

private val homeSavePlaylists: List<SavePlaylist>
    get() = ContentSource.fixtureCatalog?.savePlaylists().orEmpty()

private fun LazyGridScope.homeCards(items: List<FeedItem>, width: Float, live: Boolean, onAction: (HomeAction) -> Unit,
    postInteractions: PostCardInteractions?, onFiltered: (String) -> Unit) {
    items(items, key = { it.id }, span = {
        if (it is FeedItem.Shorts || it is FeedItem.Post) GridItemSpan(maxLineSpan) else GridItemSpan(1)
    }, contentType = { it.javaClass.simpleName }) { item ->
        Box((if (LocalMotionScale.current > 0f) Modifier.animateItem() else Modifier).padding(bottom = if (item is FeedItem.Post) 16.dp else 24.dp)) {
            FeedCard(item, compact = width < 528f, windowWidth = width, live, onAction, postInteractions, onFiltered)
        }
    }
}

@Composable
private fun HomeTopBar(onAction: (HomeAction) -> Unit) {
    Row(Modifier.fillMaxWidth().height(DesignTokens.TopBarHeight).testTag("home-topbar"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(117.dp).fillMaxHeight().clickable(role = Role.Button) {
            onAction(HomeAction.Navigate(HomeNavigationRequest.Destination(HomeDestination.Home)))
        }.appDescription(R.string.a11y_litube_home), contentAlignment = Alignment.CenterStart) {
            LitubeBrand(Modifier.padding(start = 12.dp))
        }
        Spacer(Modifier.weight(1f))
        AppIconButton(AppIcon.Search, stringResource(R.string.a11y_search_youtube)) { onAction(HomeAction.OpenSearch) }
    }
}

@Composable
private fun ChipStrip(selected: String, chips: List<String>, catalog: Boolean, onAction: (HomeAction) -> Unit, swipeTabs: SwipeTabsState<String>) {
    val extraHeight = with(LocalDensity.current) { (20.sp.toDp() - 20.dp).coerceAtLeast(0.dp) }
    LazyRow(Modifier.fillMaxWidth().height(48.dp + extraHeight).testTag("home-chips"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
        item {
            Box(Modifier.padding(end = 12.dp).size(width = 48.dp, height = 32.dp + extraHeight)
                .clip(RoundedCornerShape(2.dp)).background(DesignTokens.Surface)
                .clickable(role = Role.Button) { onAction(HomeAction.Navigate(HomeNavigationRequest.Explore)) }
                .appDescription(R.string.a11y_explore), contentAlignment = Alignment.Center) {
                AppIcon(AppIcon.Explore)
            }
        }
        items(chips) { chip ->
            val fraction = swipeTabs.fraction(chip)
            Box(Modifier.widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).background(lerpColor(DesignTokens.Surface, DesignTokens.Ink, fraction))
                .selectable(chip == selected, role = Role.Tab) { onAction(HomeAction.SelectChip(chip)) }.padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center) {
                val labelResource = if (catalog) when (HomeCatalog.forFilter(chip)) {
                    HomeCatalog.Popular -> R.string.download_filter_all
                    HomeCatalog.MusicCharts -> R.string.home_music_charts
                    HomeCatalog.Gaming -> R.string.home_popular_gaming
                    HomeCatalog.Sports -> R.string.home_popular_sports
                    HomeCatalog.News -> R.string.home_top_news
                    null -> null
                } else when (chip) {
                    "All" -> R.string.download_filter_all
                    "Music" -> R.string.home_music_videos
                    "Gaming" -> R.string.ui_gaming
                    "Live" -> R.string.ui_live
                    "News" -> R.string.ui_news
                    "Sports" -> R.string.ui_sports
                    else -> null
                }
                val label = labelResource?.let { stringResource(it) } ?: chip
                AppText(label, size = 14, line = 20, weight = FontWeight.Medium, color = lerpColor(DesignTokens.Ink, DesignTokens.Background, fraction))
            }
        }
    }
}

@Composable
private fun EmptyHome(content: HomeContent.Empty, showTools: Boolean, wide: Boolean, onAction: (HomeAction) -> Unit,
    showMessage: Boolean = true) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("home-empty"), horizontalAlignment = Alignment.CenterHorizontally) {
        if (showTools) {
            Spacer(Modifier.height(if (wide) 76.dp else 60.dp))
            LitubeMark(Modifier.size(width = 80.dp, height = 55.dp))
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 23.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppIconButton(AppIcon.Explore, stringResource(R.string.a11y_explore), diameter = 40.dp, background = DesignTokens.Surface) { onAction(HomeAction.Navigate(HomeNavigationRequest.Explore)) }
                Box(Modifier.weight(1f).height(40.dp).clip(CircleShape).background(DesignTokens.Surface)
                    .clickable(role = Role.Button) { onAction(HomeAction.OpenSearch) }
                    .appDescription(R.string.a11y_search_youtube).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                    AppText(stringResource(R.string.a11y_search_youtube), size = 16, line = 22, color = Color(0xFF909090))
                }
                AppIconButton(AppIcon.Voice, stringResource(R.string.a11y_voice_search), diameter = 40.dp, background = DesignTokens.Surface) { onAction(HomeAction.Navigate(HomeNavigationRequest.VoiceSearch)) }
            }
            Spacer(Modifier.height(48.dp))
        } else Spacer(Modifier.height(12.dp))
        Column(Modifier.padding(horizontal = 16.dp).widthIn(max = 392.dp).fillMaxWidth().testTag("empty-message")
            .messageCardShadow()
            .background(DesignTokens.Background, RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            AppText(content.title.ifBlank { stringResource(R.string.home_empty_title) }, size = 24, line = 32, weight = FontWeight.Black, align = TextAlign.Center)
            if (showMessage) {
                Spacer(Modifier.height(12.dp))
                AppText(content.message.ifBlank { stringResource(R.string.home_empty_message) }, size = 14, line = 20, color = DesignTokens.Secondary, align = TextAlign.Center)
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun ErrorHome(onAction: (HomeAction) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("home-error"),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        AppText(stringResource(R.string.ui_something_went_wrong), size = 20, line = 28, weight = FontWeight.Bold)
        AppText(stringResource(R.string.ui_please_try_again), modifier = Modifier.padding(top = 8.dp, bottom = 20.dp), color = DesignTokens.Secondary)
        PillButton(stringResource(R.string.retry)) { onAction(HomeAction.Refresh) }
    }
}

@Composable
internal fun PillButton(label: String, onClick: () -> Unit) {
    Box(Modifier.clip(CircleShape).background(DesignTokens.Surface).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        AppText(label, weight = FontWeight.Medium)
    }
}

@Composable
private fun RetryRow(label: String, retry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        AppText(label, Modifier.weight(1f), color = DesignTokens.Secondary)
        PillButton(stringResource(R.string.retry), retry)
    }
}

@Composable
private fun HomeSkeleton(width: Float, topInset: Dp) {
    val brush = rememberShimmerBrush()
    LazyVerticalGrid(
        GridCells.Fixed(HomeLayout.columns(width)),
        Modifier.fillMaxSize().testTag("home-skeleton").clearAndSetSemantics {},
        contentPadding = PaddingValues(
            start = HomeLayout.outerPadding(width).dp,
            end = HomeLayout.outerPadding(width).dp,
            top = topInset,
            bottom = 24.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.GridGap),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        items(12) { index ->
            Column(Modifier.testTag("skeleton-card-$index")) {
                SkeletonBox(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9)
                        .testTag("skeleton-thumb-$index"),
                    radiusDp = if (width < 528f) 0 else SkeletonRadius.CARD,
                    brush = brush,
                )
                Row(
                    Modifier.padding(
                        start = if (width < 528) 12.dp else 0.dp,
                        top = 10.dp,
                        end = if (width < 528) 12.dp else 0.dp,
                    ),
                    verticalAlignment = Alignment.Top,
                ) {
                    SkeletonCircle(40.dp, brush, Modifier.testTag("skeleton-avatar-$index"))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SkeletonTextLine(0.92f, 15.dp, SkeletonRadius.TITLE, brush)
                        SkeletonTextLine(0.54f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                    }
                }
            }
        }
    }
}

@Composable
internal fun LoadingSpinner() {
    val rotationState = rememberInfiniteTransition(label = "loading").animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(800, easing = LinearEasing)), label = "rotation",
    )
    val track = DesignTokens.Ghost
    val sweep = DesignTokens.Secondary
    Canvas(Modifier.size(32.dp).appDescription(R.string.a11y_loading)) {
        val stroke = 2.dp.toPx()
        val style = Stroke(stroke)
        drawCircle(track, radius = size.minDimension / 2 - stroke / 2, style = style)
        drawArc(sweep, rotationState.value + 225f, 90f, false,
            topLeft = Offset(stroke / 2, stroke / 2), size = Size(size.width - stroke, size.height - stroke), style = style)
    }
}
