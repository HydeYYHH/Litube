package com.hhst.youtubelite.settings.presentation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.motionDuration
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppStyle

private val PLAYER_GESTURE_ROWS = listOf(
    Triple(PreferenceKeys.GESTURE_TAP_WINDOWED, PreferenceKeys.GESTURE_TAP_FULLSCREEN, R.string.gesture_single_tap),
    Triple(PreferenceKeys.GESTURE_DOUBLE_TAP_WINDOWED, PreferenceKeys.GESTURE_DOUBLE_TAP_FULLSCREEN, R.string.gesture_double_tap),
    Triple(PreferenceKeys.GESTURE_LONG_PRESS_WINDOWED, PreferenceKeys.GESTURE_LONG_PRESS_FULLSCREEN, R.string.gesture_long_press_speed),
    Triple(PreferenceKeys.GESTURE_BRIGHTNESS_WINDOWED, PreferenceKeys.GESTURE_BRIGHTNESS_FULLSCREEN, R.string.brightness),
    Triple(PreferenceKeys.GESTURE_VOLUME_WINDOWED, PreferenceKeys.GESTURE_VOLUME_FULLSCREEN, R.string.volume),
    Triple(PreferenceKeys.GESTURE_SEEK_WINDOWED, PreferenceKeys.GESTURE_SEEK_FULLSCREEN, R.string.gesture_seek),
    Triple(PreferenceKeys.GESTURE_FULLSCREEN_WINDOWED, PreferenceKeys.GESTURE_FULLSCREEN_FULLSCREEN, R.string.gesture_fullscreen_swipe),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GestureSettings(
    preferences: Map<String, Boolean>,
    onToggle: (String, Boolean) -> Unit,
) {
    val embedded = stringResource(R.string.enable_in_embedded)
    val fullscreen = stringResource(R.string.enable_in_fullscreen)

    SettingsGroup(stringResource(R.string.player))
    PLAYER_GESTURE_ROWS.forEach { (windowed, full, title) ->
        val windowedOn = preferences[windowed] == true
        val fullOn = preferences[full] == true
        Column(
            Modifier
                .fillMaxWidth()
                .testTag("gesture-$windowed")
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            AppText(
                stringResource(title),
                size = 16,
                line = 22,
                weight = FontWeight.Normal,
                color = DesignTokens.Ink,
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GestureScopeCapsule(
                    label = embedded,
                    active = windowedOn,
                    modifier = Modifier.testTag("gesture-toggle-$windowed"),
                    onToggle = { onToggle(windowed, !windowedOn) },
                )
                GestureScopeCapsule(
                    label = fullscreen,
                    active = fullOn,
                    modifier = Modifier.testTag("gesture-toggle-$full"),
                    onToggle = { onToggle(full, !fullOn) },
                )
            }
        }
    }

    SettingsGroup(stringResource(R.string.in_app_mini_player), showDivider = true)
    SettingsToggle(
        stringResource(R.string.gesture_mini_move_resize),
        "",
        PreferenceKeys.GESTURE_MINI_MOVE_RESIZE,
        preferences,
        onToggle,
    )
    SettingsToggle(
        stringResource(R.string.gesture_mini_collapse),
        "",
        PreferenceKeys.GESTURE_MINI_COLLAPSE,
        preferences,
        onToggle,
    )

    SettingsGroup(stringResource(R.string.interface_category), showDivider = true)
    SettingsToggle(
        stringResource(R.string.settings_auto_hide_navigation),
        "",
        PreferenceKeys.AUTO_HIDE_NAVIGATION,
        preferences,
        onToggle,
    )
}

@Composable
private fun GestureScopeCapsule(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    val haptic = rememberHapticAction()
    val motionScale = LocalMotionScale.current
    val interactions = rememberAppInteractions()
    val bg by animateColorAsState(
        targetValue = if (active) AppStyle.TonalContainer else DesignTokens.Surface,
        animationSpec = tween(motionDuration(140, motionScale)),
        label = "gesture-capsule-bg",
    )
    val fg by animateColorAsState(
        targetValue = if (active) AppStyle.OnTonalContainer else DesignTokens.Secondary,
        animationSpec = tween(motionDuration(140, motionScale)),
        label = "gesture-capsule-fg",
    )
    Row(
        modifier
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .background(bg)
            .appStateLayer(interactions, 17.dp)
            .hoverable(interactions)
            .toggleable(
                value = active,
                interactionSource = interactions,
                indication = null,
                role = Role.Checkbox,
            ) {
                haptic()
                onToggle()
            }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (active) {
            AppIcon(AppIcon.Check, Modifier.size(14.dp), color = fg)
            Spacer(Modifier.width(5.dp))
        }
        AppText(
            text = label,
            size = 13,
            line = 18,
            weight = if (active) FontWeight.Medium else FontWeight.Normal,
            color = fg,
            maxLines = 1,
        )
    }
}
