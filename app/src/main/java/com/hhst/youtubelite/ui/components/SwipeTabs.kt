package com.hhst.youtubelite.ui.components

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.clipToBounds
import com.hhst.youtubelite.ui.design.AppMotion
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.motionDuration
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs

@Stable
internal class SwipeTabsState<T : Any> internal constructor(
    internal val pager: PagerState,
    internal val tabs: State<List<T>>,
    private val selected: State<T>,
) {
    val position: Float get() = pager.currentPage + pager.currentPageOffsetFraction

    fun fraction(tab: T): Float {
        val index = tabs.value.indexOf(tab)
        return if (index < 0 || pager.pageCount == 0) {
            if (tab == selected.value) 1f else 0f
        } else (1f - abs(position - index)).coerceIn(0f, 1f)
    }
}

@Composable
internal fun <T : Any> rememberSwipeTabsState(tabs: List<T>, selected: T): SwipeTabsState<T> {
    val currentTabs = rememberUpdatedState(tabs)
    val currentSelection = rememberUpdatedState(selected)
    val pager = rememberPagerState(tabs.indexOf(selected).coerceAtLeast(0)) { currentTabs.value.size }
    return remember(pager) { SwipeTabsState(pager, currentTabs, currentSelection) }
}

/** One pager owns dragging, cancellation and settling for both the strip and page content. */
@Composable
internal fun <T : Any> SwipeTabs(
    tabs: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    swipeState: SwipeTabsState<T>? = null,
    content: @Composable (tab: T, select: (T) -> Unit) -> Unit,
) {
    if (selected !in tabs) {
        Box(modifier.clipToBounds()) { content(selected, onSelect) }
        return
    }
    val state = swipeState ?: rememberSwipeTabsState(tabs, selected)
    val pager = state.pager
    val scope = rememberCoroutineScope()
    val motion = LocalMotionScale.current
    val currentSelection by rememberUpdatedState(selected)
    val currentTabs by state.tabs
    val select by rememberUpdatedState(onSelect)
    val animate: (T) -> Unit = { tab ->
        val index = tabs.indexOf(tab)
        if (index >= 0) scope.launch {
            if (motion <= 0f) pager.scrollToPage(index)
            else pager.animateScrollToPage(index,
                animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motion), easing = AppMotion.Spatial))
        }
    }
    LaunchedEffect(selected, tabs) {
        val target = tabs.indexOf(selected)
        if (target >= 0 && target != pager.settledPage) {
            if (motion <= 0f) pager.scrollToPage(target)
            else pager.animateScrollToPage(target,
                animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motion), easing = AppMotion.Spatial))
        }
    }
    LaunchedEffect(pager, tabs) {
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            tabs.getOrNull(page)?.takeIf { it != currentSelection }?.let(select)
        }
    }
    HorizontalPager(pager, modifier.clipToBounds(), userScrollEnabled = enabled,
        key = { currentTabs[it] }, beyondViewportPageCount = 1) { page ->
        val visible = pager.layoutInfo.visiblePagesInfo.any { it.index == page }
        Box(Modifier.fillMaxSize().then(if (visible) Modifier else Modifier.clearAndSetSemantics {})) {
            content(currentTabs[page], animate)
        }
    }
}

@Composable
internal fun <T : Any, S : Any> SwipeTabContent(
    tabs: List<T>,
    selected: T,
    state: S,
    onSelect: (T) -> Unit,
    emptyState: (T) -> S,
    retainContent: (current: S, previous: S) -> S,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    resetKey: Any? = null,
    swipeState: SwipeTabsState<T>? = null,
    content: @Composable (S, Boolean) -> Unit,
) {
    val pages = remember(resetKey) { mutableStateMapOf<T, S>() }
    val displayed = pages[selected]?.let { retainContent(state, it) } ?: state
    SideEffect { pages[selected] = displayed }
    SwipeTabs(tabs, selected, onSelect, modifier, enabled, swipeState) { tab, _ ->
        Box(Modifier.fillMaxSize().then(if (tab == selected) Modifier else Modifier.clearAndSetSemantics {})) {
            CompositionLocalProvider(LocalMotionScale provides if (tab == selected) LocalMotionScale.current else 0f) {
                content(if (tab == selected) displayed else pages[tab] ?: emptyState(tab), tab == selected)
            }
        }
    }
}
