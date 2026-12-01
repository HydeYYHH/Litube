package com.hhst.youtubelite.ui.components

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import com.hhst.youtubelite.ui.design.AppMotion
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.motionDuration
import kotlinx.coroutines.launch

/** One pager owns dragging, cancellation and settling for both the strip and page content. */
@Composable
internal fun <T : Any> SwipeTabs(
    tabs: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable (tab: T, select: (T) -> Unit) -> Unit,
) {
    val pager = rememberPagerState(tabs.indexOf(selected).coerceAtLeast(0)) { tabs.size }
    val scope = rememberCoroutineScope()
    val motion = LocalMotionScale.current
    val currentSelection by rememberUpdatedState(selected)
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
        if (target >= 0 && target != pager.settledPage && !pager.isScrollInProgress) {
            // External route restoration has already selected its target; strip taps and touch gestures use the pager's own continuous motion above.
            pager.scrollToPage(target)
        }
    }
    LaunchedEffect(pager, tabs) {
        snapshotFlow { pager.settledPage }.collect { page ->
            tabs.getOrNull(page)?.takeIf { it != currentSelection }?.let(select)
        }
    }
    HorizontalPager(pager, modifier.clipToBounds(), userScrollEnabled = enabled,
        key = { tabs[it] }, beyondViewportPageCount = 1) { page ->
        Box(Modifier.fillMaxSize()) {
            content(tabs[page], animate)
        }
    }
}
