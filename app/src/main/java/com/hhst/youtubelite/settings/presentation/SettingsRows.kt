package com.hhst.youtubelite.settings.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.ui.components.AppSwitch
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.ThemeMode

@Composable
internal fun SettingsGroup(label: String, showDivider: Boolean = false) {
    Column(Modifier.fillMaxWidth()) {
        if (showDivider) {
            Box(
                Modifier
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(DesignTokens.Border.copy(alpha = 0.35f)),
            )
        }
        AppText(
            label,
            Modifier.padding(
                start = 16.dp,
                end = 16.dp,
                top = if (showDivider) 8.dp else 12.dp,
                bottom = 8.dp,
            ),
            size = 16,
            line = 22,
            weight = FontWeight.Bold,
            color = if (AppAppearance.mode == ThemeMode.Dynamic) AppStyle.Action else DesignTokens.Ink,
        )
    }
}

@Composable
internal fun SettingsToggle(
    title: String,
    summary: String,
    key: String,
    preferences: Map<String, Boolean>,
    onToggle: (String, Boolean) -> Unit,
) {
    val enabled = preferences[key] == true
    val haptic = rememberHapticAction()
    val interactions = rememberAppInteractions()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (summary.isBlank()) 56.dp else 64.dp)
            .appStateLayer(interactions, 0.dp)
            .hoverable(interactions)
            .toggleable(
                value = enabled,
                interactionSource = interactions,
                indication = null,
                role = Role.Switch,
            ) { haptic(); onToggle(key, it) }
            .testTag("settings-toggle-$key")
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsLabels(title, summary, Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        AppSwitch(
            enabled,
            onCheckedChange = null,
            modifier = Modifier.testTag("settings-toggle-state-$key"),
        )
    }
}

@Composable
internal fun SettingsRow(
    title: String,
    summary: String? = null,
    value: String? = null,
    tag: String,
    icon: AppIcon? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    val sub = summary?.takeIf { it.isNotBlank() } ?: value
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (sub.isNullOrBlank()) 54.dp else 62.dp)
            .then(
                if (onClick != null) Modifier
                    .appStateLayer(interactions, 0.dp)
                    .hoverable(interactions)
                    .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
                        haptic()
                        onClick()
                    }
                else Modifier,
            )
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            AppIcon(icon, Modifier.size(24.dp), color = DesignTokens.Ink)
            Spacer(Modifier.width(20.dp))
        }
        Column(Modifier.weight(1f)) {
            AppText(title, size = 16, line = 22, weight = FontWeight.Normal, color = DesignTokens.Ink)
            if (!sub.isNullOrBlank()) {
                Row(
                    Modifier.padding(top = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (trailing != null) {
                        trailing()
                        Spacer(Modifier.width(6.dp))
                    }
                    AppText(sub, size = 14, line = 20, color = DesignTokens.Secondary)
                }
            }
        }
    }
}

@Composable
internal fun SettingsLabels(title: String, summary: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        AppText(title, size = 16, line = 22, weight = FontWeight.Normal, color = DesignTokens.Ink)
        if (!summary.isNullOrBlank()) {
            AppText(summary, Modifier.padding(top = 3.dp), size = 14, line = 20, color = DesignTokens.Secondary)
        }
    }
}
