package com.hhst.youtubelite.ui.components

import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import com.hhst.youtubelite.music.MusicActivity

enum class MainTab(val label: String) { Home("Home"), Music("Music"), Shorts("Shorts"), Subscriptions("Subscriptions"), You("You") }

object MainTabs {
    internal const val EXTRA_TAB_SIGNED_IN = "navigation_tab_signed_in"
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
    }?.putExtra(NativeActivity.EXTRA_TAB_NAVIGATION, true)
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
