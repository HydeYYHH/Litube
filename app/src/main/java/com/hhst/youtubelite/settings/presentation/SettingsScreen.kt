package com.hhst.youtubelite.settings.presentation

import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.AppLocale
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.settings.domain.SettingsPage
import com.hhst.youtubelite.ui.components.AppAlertDialog
import com.hhst.youtubelite.ui.appPageTransition
import com.hhst.youtubelite.ui.components.AppTextButton
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppIconButton
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.labelResource
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.ThemeMode
import java.util.Locale

@Composable
fun SettingsScreen(
    page: SettingsPage,
    preferences: Map<String, Boolean>,
    notificationsEnabled: Boolean,
    onNavigate: (SettingsPage) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onAbout: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onAdvanced: (() -> Unit)? = null,
    onSelectTheme: (ThemeMode) -> Unit = {},
    onSelectLanguage: (String) -> Unit = {},
    youtubePreferences: @Composable () -> Unit = {},
    keywordFilters: @Composable () -> Unit = {},
    firstScreen: MainTab = MainTab.Home,
    onSelectFirstScreen: (MainTab) -> Unit = {},
    onGestureChange: (Map<String, Boolean>) -> Unit = { values -> values.forEach { (key, value) -> onToggle(key, value) } },
) {
    Column(modifier.fillMaxSize().background(DesignTokens.Background).testTag("settings-screen")) {
        SettingsTopBar(stringResource(when (page) {
            SettingsPage.Home -> R.string.settings_title
            SettingsPage.General -> R.string.settings_general
            SettingsPage.Playback -> R.string.settings_playback
            SettingsPage.Notifications -> R.string.settings_notifications
            SettingsPage.YouTube -> R.string.youtube_preferences_title
            SettingsPage.Gestures -> R.string.gesture
            SettingsPage.KeywordFilter -> R.string.keyword_filter_title
        }), onBack)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            val motionScale = LocalMotionScale.current
            val layoutDirection = LocalLayoutDirection.current
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    appPageTransition(
                        forward = targetState != SettingsPage.Home,
                        motionScale = motionScale,
                        layoutDirection = layoutDirection,
                    )
                },
                label = "settings-page",
            ) { currentPage ->
                Column(Modifier.align(Alignment.TopCenter).widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight()
                    .then(if (currentPage == SettingsPage.YouTube) Modifier else Modifier.verticalScroll(rememberScrollState()))
                    .testTag("settings-page-${currentPage.argument}")) {
                    when (currentPage) {
                        SettingsPage.Home -> SettingsHome(onNavigate, onAbout, onAdvanced)
                        SettingsPage.General -> GeneralSettings(preferences, onToggle, onSelectTheme, onSelectLanguage,
                            firstScreen, onSelectFirstScreen)
                        SettingsPage.Playback -> PlaybackSettings(preferences, onToggle)
                        SettingsPage.Notifications -> NotificationSettings(notificationsEnabled, onOpenNotificationSettings)
                        SettingsPage.YouTube -> youtubePreferences()
                        SettingsPage.Gestures -> GestureSettings(preferences, onToggle)
                        SettingsPage.KeywordFilter -> keywordFilters()
                    }
                    if (currentPage != SettingsPage.YouTube) Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsTopBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(DesignTokens.TopBarHeight)
            .background(DesignTokens.Background)
            .testTag("settings-topbar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconButton(AppIcon.Back, stringResource(R.string.a11y_back), diameter = 48.dp, onClick = onBack)
        AppText(title, Modifier.padding(end = 16.dp), size = 20, line = 28, weight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun SettingsHome(onNavigate: (SettingsPage) -> Unit, onAbout: () -> Unit, onAdvanced: (() -> Unit)?) {
    SettingsGroup(stringResource(R.string.settings_group_preferences))
    SettingsRow(
        stringResource(R.string.settings_general),
        tag = "settings-row-general",
        icon = AppIcon.Device,
    ) { onNavigate(SettingsPage.General) }
    SettingsRow(
        stringResource(R.string.settings_playback),
        tag = "settings-row-playback",
        icon = AppIcon.Play,
    ) { onNavigate(SettingsPage.Playback) }
    SettingsRow(
        stringResource(R.string.gesture),
        tag = "settings-row-gestures",
        icon = AppIcon.Explore,
    ) { onNavigate(SettingsPage.Gestures) }
    SettingsRow(
        stringResource(R.string.settings_notifications),
        tag = "settings-row-notifications",
        icon = AppIcon.Bell,
    ) { onNavigate(SettingsPage.Notifications) }
    SettingsRow(
        stringResource(R.string.youtube_preferences_title),
        tag = "settings-row-youtube",
        icon = AppIcon.You,
    ) { onNavigate(SettingsPage.YouTube) }
    SettingsRow(
        stringResource(R.string.keyword_filter_title),
        tag = "settings-row-keyword-filter",
        icon = AppIcon.Block,
    ) { onNavigate(SettingsPage.KeywordFilter) }
    if (onAdvanced != null) {
        SettingsRow(
            stringResource(R.string.settings_advanced),
            tag = "settings-row-advanced",
            icon = AppIcon.Filter,
            onClick = onAdvanced,
        )
    }
    SettingsGroup(stringResource(R.string.settings_group_about), showDivider = true)
    SettingsRow(
        stringResource(R.string.settings_about_title),
        tag = "settings-row-about",
        icon = AppIcon.Info,
        onClick = onAbout,
    )
}

@Composable
private fun themeModeLabel(mode: ThemeMode): String = stringResource(when (mode) {
    ThemeMode.System -> R.string.settings_theme_system
    ThemeMode.Light -> R.string.settings_theme_light
    ThemeMode.Dark -> R.string.settings_theme_dark
    ThemeMode.DarkGray -> R.string.settings_theme_dark_gray
    ThemeMode.Dynamic -> R.string.settings_theme_dynamic
})

@Composable
private fun GeneralSettings(
    preferences: Map<String, Boolean>,
    onToggle: (String, Boolean) -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
    onSelectLanguage: (String) -> Unit,
    firstScreen: MainTab,
    onSelectFirstScreen: (MainTab) -> Unit,
) {
    var themeDialog by remember { mutableStateOf(false) }
    var languageDialog by remember { mutableStateOf(false) }
    var firstScreenDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

    SettingsRow(
        stringResource(R.string.settings_theme),
        value = themeModeLabel(AppAppearance.mode),
        tag = "settings-row-theme",
        trailing = { ThemeSwatchDot(AppAppearance.mode) },
        onClick = { themeDialog = true },
    )
    SettingsRow(
        stringResource(R.string.settings_language),
        value = if (AppLocale.tag(context).isBlank()) stringResource(R.string.settings_theme_system)
            else AppLocale.OPTIONS.firstOrNull { it.first == AppLocale.tag(context) }?.second
                ?: Locale.forLanguageTag(AppLocale.tag(context)).displayName,
        tag = "settings-row-language",
        onClick = { languageDialog = true },
    )
    SettingsRow(
        stringResource(R.string.settings_first_screen),
        value = stringResource(firstScreen.labelResource),
        tag = "settings-row-first-screen",
        onClick = { firstScreenDialog = true },
    )
    SettingsToggle(
        stringResource(R.string.settings_hide_shorts),
        stringResource(R.string.settings_hide_shorts_summary),
        PreferenceKeys.ENABLE_HIDE_SHORTS,
        preferences,
        onToggle,
    )
    SettingsToggle(
        stringResource(R.string.settings_hide_related_videos),
        "",
        PreferenceKeys.HIDE_RELATED_VIDEOS,
        preferences,
        onToggle,
    )
    SettingsToggle(
        stringResource(R.string.settings_online_search_suggestions),
        "",
        PreferenceKeys.ONLINE_SEARCH_SUGGESTIONS,
        preferences,
        onToggle,
    )
    SettingsToggle(
        stringResource(R.string.settings_private_browsing),
        stringResource(R.string.settings_private_browsing_summary),
        PreferenceKeys.PRIVATE_BROWSING,
        preferences,
        onToggle,
    )
    SettingsToggle(
        stringResource(R.string.settings_data_saver),
        "",
        PreferenceKeys.DATA_SAVER,
        preferences,
        onToggle,
    )

    if (firstScreenDialog) RadioDialog(
        title = stringResource(R.string.settings_first_screen),
        options = MainTab.entries.map { stringResource(it.labelResource) to (it == firstScreen) },
        tag = "first-screen-dialog",
        onSelect = { index -> onSelectFirstScreen(MainTab.entries[index]); firstScreenDialog = false },
        onDismiss = { firstScreenDialog = false })
    if (themeDialog) RadioDialog(
        title = stringResource(R.string.settings_theme),
        options = ThemeMode.entries.map { mode -> themeModeLabel(mode) to (mode == AppAppearance.mode) },
        tag = "theme-dialog",
        onSelect = { index -> onSelectTheme(ThemeMode.entries[index]); themeDialog = false },
        onDismiss = { themeDialog = false })
    if (languageDialog) RadioDialog(
        title = stringResource(R.string.settings_language),
        options = AppLocale.OPTIONS.map { (tag, label) ->
            (if (tag.isBlank()) stringResource(R.string.settings_theme_system) else label) to (tag == AppLocale.tag(context))
        },
        tag = "language-dialog",
        onSelect = { index -> onSelectLanguage(AppLocale.OPTIONS[index].first); languageDialog = false },
        onDismiss = { languageDialog = false })
}

@Composable
private fun PlaybackSettings(preferences: Map<String, Boolean>, onToggle: (String, Boolean) -> Unit) {
    SettingsGroup(stringResource(R.string.settings_playback))
    SettingsToggle(
        stringResource(R.string.settings_background_play),
        stringResource(R.string.settings_background_play_summary),
        PreferenceKeys.ENABLE_BACKGROUND_PLAY,
        preferences,
        onToggle,
    )
    SettingsToggle(
        stringResource(R.string.settings_pip),
        stringResource(R.string.settings_pip_summary),
        PreferenceKeys.ENABLE_PIP,
        preferences,
        onToggle,
    )
    SettingsToggle(
        stringResource(R.string.settings_remember_position),
        stringResource(R.string.settings_remember_position_summary),
        PreferenceKeys.REMEMBER_LAST_POSITION,
        preferences,
        onToggle,
    )
    SettingsToggle(stringResource(R.string.remember_playback_speed), stringResource(R.string.video_speed_memory_summary),
        PreferenceKeys.REMEMBER_PLAYBACK_SPEED, preferences, onToggle)
    SettingsToggle(stringResource(R.string.remember_quality), stringResource(R.string.video_quality_memory_summary),
        PreferenceKeys.REMEMBER_QUALITY, preferences, onToggle)
    SettingsGroup(stringResource(R.string.ui_music), showDivider = true)
    SettingsToggle(stringResource(R.string.music_remember_position), stringResource(R.string.music_position_memory_summary),
        PreferenceKeys.REMEMBER_MUSIC_POSITION, preferences, onToggle)
    SettingsToggle(stringResource(R.string.music_remember_speed), stringResource(R.string.music_speed_memory_summary),
        PreferenceKeys.REMEMBER_MUSIC_SPEED, preferences, onToggle)
    SettingsToggle(stringResource(R.string.music_remember_quality), stringResource(R.string.music_quality_memory_summary),
        PreferenceKeys.REMEMBER_AUDIO_QUALITY, preferences, onToggle)
    SettingsToggle(
        stringResource(R.string.music_audio_only),
        stringResource(R.string.music_audio_only_summary),
        PreferenceKeys.MUSIC_AUDIO_ONLY,
        preferences,
        onToggle,
    )
    SettingsToggle(
        stringResource(R.string.music_autoplay),
        stringResource(R.string.music_autoplay_summary),
        PreferenceKeys.MUSIC_AUTOPLAY,
        preferences,
        onToggle,
    )
    SettingsGroup(stringResource(R.string.settings_podcasts), showDivider = true)
    SettingsToggle(stringResource(R.string.podcast_remember_position), stringResource(R.string.podcast_position_memory_summary),
        PreferenceKeys.REMEMBER_PODCAST_POSITION, preferences, onToggle)
    SettingsToggle(stringResource(R.string.podcast_remember_speed), stringResource(R.string.podcast_speed_memory_summary),
        PreferenceKeys.REMEMBER_PODCAST_SPEED, preferences, onToggle)
}

@Composable
private fun ThemeSwatchDot(mode: ThemeMode) {
    val swatch = when (mode) {
        ThemeMode.System -> DesignTokens.Secondary
        ThemeMode.Light -> Color(0xFFFFFFFF)
        ThemeMode.Dark -> Color(0xFF0F0F0F)
        ThemeMode.DarkGray -> Color(0xFF2B2B2B)
        ThemeMode.Dynamic -> MaterialTheme.colorScheme.primary
    }
    Box(
        Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(swatch)
            .border(0.75.dp, DesignTokens.Border, CircleShape),
    )
}

@Composable
private fun NotificationSettings(notificationsEnabled: Boolean, onOpen: () -> Unit) {
    SettingsRow(
        stringResource(R.string.settings_notifications),
        value = stringResource(if (notificationsEnabled) R.string.settings_notifications_state_on
        else R.string.settings_notifications_state_off),
        tag = "settings-notifications-state",
    )
    SettingsRow(
        stringResource(R.string.settings_open_system_settings),
        stringResource(R.string.settings_open_system_settings_summary),
        tag = "settings-open-notification-settings",
        onClick = onOpen,
    )
}

@Composable
internal fun RadioDialog(
    title: String,
    options: List<Pair<String, Boolean>>,
    tag: String,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = rememberHapticAction()
    AppAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppStyle.SheetPanel,
        fullBleedContent = true,
        title = { AppText(title, size = 18, line = 24, weight = FontWeight.Medium) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag(tag)) {
                options.forEachIndexed { index, (label, selected) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(if (selected) AppStyle.TonalContainer.copy(alpha = 0.55f) else Color.Transparent)
                            .selectable(selected = selected, role = Role.RadioButton, onClick = { if (!selected) haptic(); onSelect(index) })
                            .testTag("$tag-option-$index")
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppText(
                            label,
                            Modifier.weight(1f),
                            size = 14,
                            line = 20,
                            weight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = DesignTokens.Ink,
                        )
                        if (selected) AppIcon(AppIcon.Check, Modifier.size(18.dp), color = AppStyle.Action)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            AppTextButton(onClick = onDismiss) {
                AppText(stringResource(R.string.cancel))
            }
        },
    )
}
