package com.hhst.youtubelite.settings.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.ui.appPageTransition
import com.hhst.youtubelite.ui.components.AppSlider
import com.hhst.youtubelite.ui.components.AppSwitch
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppIconButton
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppStyle

@Composable
fun AdvancedScreen(
    preferences: Map<String, Boolean>,
    onToggle: (String, Boolean) -> Unit,
    onBack: () -> Unit,
    onOpenData: () -> Unit,
    haptics: HapticsSettings,
    modifier: Modifier = Modifier,
    onOpenGestures: () -> Unit = {},
) {
    var showingSponsorBlock by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showingSponsorBlock) { showingSponsorBlock = false }
    val motionScale = LocalMotionScale.current
    val layoutDirection = LocalLayoutDirection.current

    Column(modifier.fillMaxSize().background(DesignTokens.Background).testTag("advanced-screen")) {
        AdvancedTopBar(
            title = stringResource(if (showingSponsorBlock) R.string.sponsorblock else R.string.settings_advanced),
            onBack = { if (showingSponsorBlock) showingSponsorBlock = false else onBack() },
        )
        Box(Modifier.fillMaxWidth().weight(1f)) {
            AnimatedContent(
                targetState = showingSponsorBlock,
                transitionSpec = {
                    appPageTransition(
                        forward = targetState,
                        motionScale = motionScale,
                        layoutDirection = layoutDirection,
                    )
                },
                label = "advanced-subpage",
            ) { sponsorBlockPage ->
                if (sponsorBlockPage) {
                    val enabledSponsorCount = SPONSOR_ROWS.count { preferences[it.first] == true }
                    Column(
                        Modifier
                            .align(Alignment.TopCenter)
                            .widthIn(max = 720.dp)
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .testTag("advanced-page-sponsorblock"),
                    ) {
                        SponsorBlockSummaryBar(
                            enabledCount = enabledSponsorCount,
                            totalCount = SPONSOR_ROWS.size,
                            onToggleAll = { enable ->
                                SPONSOR_ROWS.forEach { (key, _) -> onToggle(key, enable) }
                            },
                        )
                        SettingsGroup(stringResource(R.string.sponsorblock), showDivider = true)
                        SponsorBlockToggles(preferences, onToggle)
                        Spacer(Modifier.height(24.dp))
                    }
                } else {
                    val enabledSponsorCount = SPONSOR_ROWS.count { preferences[it.first] == true }
                    Column(
                        Modifier
                            .align(Alignment.TopCenter)
                            .widthIn(max = 720.dp)
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .testTag("advanced-page"),
                    ) {
                        SettingsGroup(stringResource(R.string.interface_category))
                        HapticsRow(haptics)
                        SettingsToggle(
                            stringResource(R.string.display_dislikes),
                            stringResource(R.string.display_dislikes_summary),
                            PreferenceKeys.ENABLE_DISPLAY_DISLIKES,
                            preferences,
                            onToggle,
                        )
                        SettingsToggle(
                            stringResource(R.string.show_likes),
                            "",
                            PreferenceKeys.ENABLE_SHOW_LIKES,
                            preferences,
                            onToggle,
                        )

                        SettingsGroup(stringResource(R.string.player), showDivider = true)
                        SettingsToggle(stringResource(R.string.remember_quality), "",
                            PreferenceKeys.REMEMBER_QUALITY, preferences, onToggle)
                        SettingsToggle(stringResource(R.string.remember_playback_speed), "",
                            PreferenceKeys.REMEMBER_PLAYBACK_SPEED, preferences, onToggle)
                        SettingsToggle(stringResource(R.string.autoplay), "",
                            PreferenceKeys.ENABLE_AUTOPLAY, preferences, onToggle)
                        SettingsToggle(stringResource(R.string.remember_resize_mode), "",
                            PreferenceKeys.REMEMBER_RESIZE_MODE, preferences, onToggle)
                        SettingsToggle(stringResource(R.string.use_original_title), "",
                            PreferenceKeys.USE_ORIGINAL_TITLE, preferences, onToggle)
                        SettingsRow(
                            stringResource(R.string.gesture),
                            tag = "advanced-row-gestures",
                            onClick = onOpenGestures,
                        )

                        SettingsGroup(stringResource(R.string.dearrow), showDivider = true)
                        SettingsToggle(
                            stringResource(R.string.dearrow_replace_titles),
                            stringResource(R.string.dearrow_titles_summary),
                            PreferenceKeys.DEARROW_TITLES,
                            preferences,
                            onToggle,
                        )
                        SettingsToggle(
                            stringResource(R.string.dearrow_replace_thumbnails),
                            stringResource(R.string.dearrow_thumbnails_summary),
                            PreferenceKeys.DEARROW_THUMBNAILS,
                            preferences,
                            onToggle,
                        )

                        SettingsGroup(stringResource(R.string.settings_group_system), showDivider = true)
                        SettingsRow(
                            title = stringResource(R.string.sponsorblock),
                            value = "$enabledSponsorCount / ${SPONSOR_ROWS.size}",
                            tag = "advanced-row-sponsorblock",
                            onClick = { showingSponsorBlock = true },
                        )
                        SettingsRow(
                            stringResource(R.string.settings_backup_restore),
                            tag = "advanced-row-data",
                            onClick = onOpenData,
                        )
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SponsorBlockSummaryBar(
    enabledCount: Int,
    totalCount: Int,
    onToggleAll: (Boolean) -> Unit,
) {
    val anyEnabled = enabledCount > 0
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .appStateLayer(interactions, 0.dp)
            .toggleable(
                value = anyEnabled,
                interactionSource = interactions,
                indication = null,
                role = Role.Switch,
            ) {
                haptic()
                onToggleAll(!anyEnabled)
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            AppText(
                stringResource(R.string.sponsorblock),
                size = 16,
                line = 22,
                weight = FontWeight.Normal,
                color = DesignTokens.Ink,
            )
            AppText(
                "$enabledCount / $totalCount",
                size = 13,
                line = 18,
                color = DesignTokens.Secondary,
            )
        }
        AppSwitch(checked = anyEnabled, onCheckedChange = null)
    }
}

@Composable
private fun AdvancedTopBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(DesignTokens.TopBarHeight)
            .background(DesignTokens.Background)
            .testTag("advanced-topbar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconButton(AppIcon.Back, stringResource(R.string.a11y_back), diameter = 48.dp, onClick = onBack)
        AppText(title, Modifier.padding(end = 16.dp), size = 20, line = 28, weight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun HapticsRow(haptics: HapticsSettings) {
    val haptic = rememberHapticAction()
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .testTag("settings-toggle-${PreferenceKeys.HAPTIC_STRENGTH}")
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppText(stringResource(R.string.haptic_strength), Modifier.weight(1f), size = 16, line = 22)
            AppText(
                "${haptics.strength}%",
                size = 14,
                line = 20,
                weight = FontWeight.Medium,
                color = if (haptics.strength > 0) AppStyle.Action else DesignTokens.Secondary,
            )
        }
        AppSlider(
            value = haptics.strength.toFloat(),
            onValueChange = { raw ->
                val prevBucket = haptics.strength / 10
                val next = raw.toInt()
                haptics.onChange(next)
                if (next / 10 != prevBucket && next > 0) haptic()
            },
            valueRange = 0f..100f,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}

private val SPONSOR_ROWS = listOf(
    PreferenceKeys.SKIP_SPONSORS to R.string.skip_sponsors,
    PreferenceKeys.SKIP_SELF_PROMO to R.string.skip_sponsors_selfpromo,
    PreferenceKeys.SKIP_INTERACTION to R.string.skip_sponsors_interaction,
    PreferenceKeys.SKIP_INTRO to R.string.skip_sponsors_intro,
    PreferenceKeys.SKIP_OUTRO to R.string.skip_sponsors_outro,
    PreferenceKeys.SKIP_PREVIEW to R.string.skip_sponsors_preview,
    PreferenceKeys.SKIP_MUSIC_OFFTOPIC to R.string.skip_sponsors_music_offtopic,
    PreferenceKeys.SKIP_FILLER to R.string.skip_sponsors_filler,
    PreferenceKeys.SKIP_POI_HIGHLIGHT to R.string.skip_sponsors_highlight,
    PreferenceKeys.SPONSOR_COUNTDOWN to R.string.sponsor_countdown,
)

@Composable
private fun SponsorBlockToggles(preferences: Map<String, Boolean>, onToggle: (String, Boolean) -> Unit) {
    SPONSOR_ROWS.forEach { (key, title) ->
        SettingsToggle(stringResource(title), "", key, preferences, onToggle)
    }
}

class HapticsSettings(
    initial: Int,
    private val commit: (Int) -> Unit,
) {
    var strength by mutableStateOf(initial)
        private set

    fun onChange(value: Int) {
        val next = value.coerceIn(0, 100)
        strength = next
        commit(next)
    }
}
