package com.hhst.youtubelite.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.ui.design.AppMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import com.hhst.youtubelite.core.HapticsController
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.library.YouActivity
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.subscriptions.SubscriptionsActivity
import com.hhst.youtubelite.ui.NativeActivity
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AutoHideNavigationBar
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.Artwork
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.LocalHideShorts
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.labelResource
import com.hhst.youtubelite.ui.design.motionDuration
import com.hhst.youtubelite.ui.design.rememberHapticAction
import kotlin.math.abs
import androidx.compose.ui.platform.LocalConfiguration
import com.hhst.youtubelite.music.MusicActivity

enum class MainTab(val label: String) { Home("Home"), Music("Music"), Shorts("Shorts"), Subscriptions("Subscriptions"), You("You") }

object MainTabs {
    internal const val EXTRA_TAB_SIGNED_IN = "navigation_tab_signed_in"
    internal const val EXTRA_INTERACTIVE_TAB = "navigation_interactive_tab"
    fun tabs(signedIn: Boolean, hideShorts: Boolean = false) =
        (if (signedIn) MainTab.entries else listOf(MainTab.Home, MainTab.Music, MainTab.Shorts, MainTab.You))
            .filterNot { hideShorts && it == MainTab.Shorts }

    /** Reuses the destination instance on tab switch so each keeps its saved scroll state. */
    fun intent(context: Context, tab: MainTab, signedIn: Boolean): Intent? = when (tab) {
        MainTab.Home -> Intent(context, HomeActivity::class.java)
            .putExtra(HomeActivity.EXTRA_SIGNED_IN, signedIn)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        MainTab.Subscriptions -> SubscriptionsActivity.intent(context, signedIn)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        MainTab.You -> YouActivity.intent(context, signedIn)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        MainTab.Music -> Intent(context, MusicActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        MainTab.Shorts -> ShortsActivity.intent(context)
            .putExtra(EXTRA_TAB_SIGNED_IN, signedIn)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }?.putExtra(EXTRA_INTERACTIVE_TAB, MainTabSnapshots.consumeNavigation(context, tab))
        ?.putExtra(NativeActivity.EXTRA_TAB_NAVIGATION, true)
        ?.putExtra(NativeActivity.EXTRA_TAB_BACKWARD, backwards(context, tab))

    private fun backwards(context: Context, target: MainTab): Boolean {
        var owner = context
        while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
        val source = when (owner) {
            is HomeActivity -> MainTab.Home
            is MusicActivity -> MainTab.Music
            is ShortsActivity -> MainTab.Shorts
            is SubscriptionsActivity -> MainTab.Subscriptions
            is YouActivity -> MainTab.You
            else -> return target == MainTab.Home
        }
        return target.ordinal < source.ordinal
    }
}

@Composable
internal fun Modifier.mainTabSwipe(
    selected: MainTab,
    signedIn: Boolean,
    enabled: Boolean = true,
    hideShorts: Boolean = false,
    onSelect: (MainTab) -> Unit,
): Modifier {
    val tabs = MainTabs.tabs(signedIn, hideShorts || LocalHideShorts.current)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val navigate by rememberUpdatedState(onSelect)
    val haptic = rememberHapticAction(HapticsController.Event.TAB)
    val offset = remember(selected) { Animatable(0f) }
    var heldOffset by remember(selected) { mutableFloatStateOf(0f) }
    var dragging by remember(selected) { mutableStateOf(false) }
    var settleJob by remember(selected) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val motion = LocalMotionScale.current
    val background = DesignTokens.Background
    val placeholder = DesignTokens.Secondary.copy(alpha = .15f)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, selected) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                settleJob?.cancel()
                scope.launch {
                    heldOffset = 0f
                    dragging = false
                    offset.snapTo(0f)
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (!enabled || selected !in tabs) return this
    return drawWithContent {
            drawContent()
            val dx = if (dragging) heldOffset else offset.value
            if (dx == 0f) return@drawWithContent
            val target = tabs.getOrNull(tabs.indexOf(selected) + if ((dx < 0f) != rtl) 1 else -1) ?: return@drawWithContent
            val left = dx + if (dx < 0f) size.width else -size.width
            clipRect {
                val shorts = target == MainTab.Shorts
                val previewColor = if (shorts) Color.White.copy(alpha = .15f) else placeholder
                drawRect(if (shorts) Color.Black else background, Offset(left, 0f), size)
                val gap = 16.dp.toPx()
                drawRoundRect(previewColor, Offset(left + gap, gap), Size(size.width * .42f, 32.dp.toPx()), CornerRadius(8.dp.toPx()))
                if (shorts) {
                    repeat(4) { index -> drawCircle(previewColor, 16.dp.toPx(),
                        Offset(left + size.width - 28.dp.toPx(), size.height*.5f + index*64.dp.toPx())) }
                    drawRoundRect(previewColor, Offset(left + gap, size.height - 144.dp.toPx()),
                        Size(size.width*.55f, 32.dp.toPx()), CornerRadius(8.dp.toPx()))
                } else {
                    var y = 88.dp.toPx()
                    val accountRows = target == MainTab.You
                    val height = if (accountRows) 36.dp.toPx() else size.width*.5f
                    repeat(if (accountRows) 6 else 3) {
                        drawRoundRect(previewColor, Offset(left + gap, y), Size(size.width - gap * 2, height), CornerRadius(12.dp.toPx()))
                        y += height + gap
                    }
                }
            }
        }
        .graphicsLayer { translationX = if (dragging) heldOffset else offset.value }
        .pointerInput(tabs, selected, rtl, motion) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val edge = 24.dp.toPx()
            if (down.position.x !in edge..(size.width - edge)) return@awaitEachGesture
            var distance = 0f
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                val movement = change.position - down.position
                if (abs(movement.x) > abs(movement.y)) {
                    // A new drag takes over the visible position, including an unfinished rebound.
                    val startOffset = if (dragging) heldOffset else offset.value
                    settleJob?.cancel()
                    distance = startOffset + movement.x
                    heldOffset = distance
                    dragging = true
                    change.consume()
                }
            } ?: return@awaitEachGesture
            val released = horizontalDrag(drag.id) { change ->
                distance += change.positionChange().x
                val forward = (distance < 0) != rtl
                val available = tabs.getOrNull(tabs.indexOf(selected) + if (forward) 1 else -1) != null
                heldOffset = distance.coerceIn(-size.width.toFloat(), size.width.toFloat()) * if (available) 1f else .2f
                change.consume()
            }
            val forward = (distance < 0) != rtl
            val destination = tabs.getOrNull(tabs.indexOf(selected) + if (forward) 1 else -1)
            val commit = released && destination != null && abs(distance) >= minOf(72.dp.toPx(), size.width * .22f)
            settleJob = scope.launch {
                offset.snapTo(heldOffset)
                dragging = false
                val end = if (commit) (if (distance < 0) -size.width else size.width).toFloat() else 0f
                offset.animateTo(end, tween(motionDuration(AppMotion.WINDOW_MS, motion), easing = AppMotion.Spatial))
                if (commit) {
                    haptic()
                    MainTabSnapshots.markNavigation(context, destination)
                    navigate(destination)
                } else {
                    heldOffset = 0f
                }
            }
        }
    }
}

@Composable
fun MainNavigationBar(tag: String, signedIn: Boolean, avatarAsset: String?, selected: MainTab? = MainTab.You, tabTagPrefix: String = "$tag-nav-", onSelect: (MainTab) -> Unit) {
    val haptic = rememberHapticAction(HapticsController.Event.TAB)
    val avatar = navigationAvatar(avatarAsset)
    val motionScale = LocalMotionScale.current
    AutoHideNavigationBar {
        Column(Modifier.fillMaxWidth().background(DesignTokens.Background).testTag("$tag-navigation")) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(DesignTokens.NavigationDivider))
            Row(Modifier.fillMaxWidth().height(DesignTokens.BottomBarHeight)) {
                MainTabs.tabs(signedIn, LocalHideShorts.current).forEach { tab ->
                    val isSelected = tab == selected
                    val indicatorColor by animateColorAsState(
                        targetValue = if (isSelected) DesignTokens.Ink.copy(alpha = 0.12f) else Color.Transparent,
                        animationSpec = tween(motionDuration(150, motionScale)),
                        label = "nav-pill-${tab.name}",
                    )
                    val contentTint by animateColorAsState(
                        targetValue = if (isSelected) DesignTokens.Ink else DesignTokens.Secondary,
                        animationSpec = tween(motionDuration(150, motionScale)),
                        label = "nav-tint-${tab.name}",
                    )
                    Column(
                        Modifier.weight(1f).fillMaxHeight()
                            .clickable(role = Role.Tab) { haptic(); onSelect(tab) }
                            .testTag("$tabTagPrefix${tab.name}").semantics { this.selected = isSelected },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            Modifier.size(width = 48.dp, height = 28.dp)
                                .clip(CircleShape)
                                .background(indicatorColor),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (signedIn && tab == MainTab.You && !avatar.isNullOrBlank()) {
                                Box(
                                    Modifier.size(24.dp)
                                        .clip(CircleShape)
                                        .then(
                                            if (isSelected) {
                                                Modifier.border(1.5.dp, DesignTokens.Ink, CircleShape)
                                                    .padding(1.5.dp)
                                                    .clip(CircleShape)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                ) {
                                    Artwork(
                                        avatar,
                                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                                        shape = CircleShape,
                                    )
                                }
                            } else {
                                AppIcon(
                                    icon = when (tab) {
                                        MainTab.Home -> if (isSelected) AppIcon.Home else AppIcon.HomeOutline
                                        MainTab.Music -> AppIcon.Music
                                        MainTab.Shorts -> AppIcon.Shorts
                                        MainTab.Subscriptions -> AppIcon.Subscriptions
                                        MainTab.You -> AppIcon.You
                                    },
                                    color = contentTint,
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        AppText(
                            stringResource(tab.labelResource),
                            size = 11,
                            line = 14,
                            weight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = contentTint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
