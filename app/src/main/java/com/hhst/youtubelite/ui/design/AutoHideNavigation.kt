package com.hhst.youtubelite.ui.design

import android.content.ContextWrapper
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt

private val LocalNavigationCollapse = staticCompositionLocalOf<AppBarCollapseState?> { null }

/** Shares measured chrome with the activity's separate floating-player composition. */
interface FloatingWindowInsetsHost {
    fun updateNavigationBar(owner: Any, topInWindow: Float?)
    fun updateAppBar(owner: Any, bottomInWindow: Float?)
    fun floatingWindowBounds(): Rect? = null
}

@Composable
internal fun NavigationScrollScope(enabled: Boolean = rememberAutoHideNavigation(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var touchExploration by remember(accessibility) { mutableStateOf(accessibility?.isTouchExplorationEnabled == true) }
    DisposableEffect(accessibility) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { touchExploration = it }
        accessibility?.addTouchExplorationStateChangeListener(listener)
        onDispose { accessibility?.removeTouchExplorationStateChangeListener(listener) }
    }
    val state = rememberAppBarCollapseState(enabled = enabled && !touchExploration)
    CompositionLocalProvider(LocalNavigationCollapse provides state) {
        Box(Modifier.nestedScroll(state.connection)) { content() }
    }
}

@Composable
internal fun rememberFloatingWindowChrome(top: Boolean): Modifier {
    val context = LocalContext.current
    val host = remember(context) {
        var current = context
        while (current !is FloatingWindowInsetsHost && current is ContextWrapper && current.baseContext !== current) {
            current = current.baseContext
        }
        current as? FloatingWindowInsetsHost
    }
    val owner = remember { Any() }
    fun publish(edge: Float?) {
        if (top) host?.updateAppBar(owner, edge) else host?.updateNavigationBar(owner, edge)
    }
    DisposableEffect(host, owner, top) {
        onDispose { publish(null) }
    }
    return Modifier.onGloballyPositioned {
        val bounds = it.boundsInWindow()
        publish((if (top) bounds.bottom else bounds.top).takeIf { bounds.height > 0f })
    }
}

@Composable
fun AutoHideNavigationBar(content: @Composable () -> Unit) {
    val state = LocalNavigationCollapse.current
    val measured = rememberFloatingWindowChrome(top = false)
    val collapse = if (state == null) Modifier else Modifier.clipToBounds().layout { measurable, constraints ->
        val bar = measurable.measure(constraints)
        state.height = bar.height.toFloat()
        val visible = (bar.height - state.hidden).roundToInt().coerceIn(0, bar.height)
        layout(bar.width, visible) { bar.placeRelative(0, 0) }
    }
    Box(measured.then(collapse)) { content() }
}
