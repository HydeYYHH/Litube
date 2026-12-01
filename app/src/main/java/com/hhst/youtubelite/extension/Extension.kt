package com.hhst.youtubelite.extension

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.hhst.youtubelite.R

enum class ExtensionKind { GROUP, TOGGLE, NAV, SLIDER }

data class Extension(
    val id: String,
    val key: String? = null,
    @param:StringRes val title: Int,
    @param:DrawableRes val icon: Int = 0,
    val children: List<Extension> = emptyList(),
    @param:StringRes val summary: Int = 0,
    val kind: ExtensionKind = if (children.isNotEmpty()) ExtensionKind.GROUP else ExtensionKind.TOGGLE,
) {
    val isGroup: Boolean get() = children.isNotEmpty()
    val isNav: Boolean get() = kind == ExtensionKind.NAV

    companion object {
        fun catalog(pipSupported: Boolean = true): List<Extension> = listOf(
            group(
                id = "interface",
                title = R.string.interface_category,
                icon = R.drawable.ic_settings,
                children = listOf(
                    Extension(id = PreferenceKeys.HAPTIC_STRENGTH, key = PreferenceKeys.HAPTIC_STRENGTH,
                        title = R.string.haptic_strength, kind = ExtensionKind.SLIDER),
                    toggle(
                        PreferenceKeys.ENABLE_DISPLAY_DISLIKES,
                        R.string.display_dislikes,
                        R.string.display_dislikes_summary,
                    ),
                    // Same RYD request as dislikes, so the privacy note applies here too.
                    toggle(
                        PreferenceKeys.ENABLE_SHOW_LIKES,
                        R.string.show_likes,
                        R.string.display_dislikes_summary,
                    ),
                    toggle(PreferenceKeys.ENABLE_HIDE_SHORTS, R.string.hide_shorts),
                    toggle(PreferenceKeys.AUTO_HIDE_NAVIGATION, R.string.settings_auto_hide_navigation),
                ),
            ),
            group(
                id = "player",
                title = R.string.player,
                icon = R.drawable.ic_play,
                children = listOf(
                    toggle(PreferenceKeys.REMEMBER_LAST_POSITION, R.string.remember_last_position),
                    toggle(PreferenceKeys.REMEMBER_QUALITY, R.string.remember_quality),
                    toggle(PreferenceKeys.REMEMBER_PLAYBACK_SPEED, R.string.remember_playback_speed),
                    toggle(PreferenceKeys.REMEMBER_MUSIC_POSITION, R.string.music_remember_position),
                    toggle(PreferenceKeys.REMEMBER_MUSIC_SPEED, R.string.music_remember_speed),
                    toggle(PreferenceKeys.REMEMBER_AUDIO_QUALITY, R.string.music_remember_quality),
                    toggle(PreferenceKeys.REMEMBER_PODCAST_POSITION, R.string.podcast_remember_position),
                    toggle(PreferenceKeys.REMEMBER_PODCAST_SPEED, R.string.podcast_remember_speed),
                    toggle(PreferenceKeys.ENABLE_AUTOPLAY, R.string.autoplay),
                    toggle(PreferenceKeys.REMEMBER_RESIZE_MODE, R.string.remember_resize_mode),
                    toggle(PreferenceKeys.USE_ORIGINAL_TITLE, R.string.use_original_title),
                ),
            ),
            group(
                id = "gesture",
                title = R.string.gesture,
                icon = R.drawable.ic_gesture,
                children = listOf(
                    group(
                        id = "gesture_windowed",
                        title = R.string.enable_in_embedded,
                        children = listOf(
                            toggle(PreferenceKeys.GESTURE_TAP_WINDOWED, R.string.gesture_single_tap),
                            toggle(PreferenceKeys.GESTURE_DOUBLE_TAP_WINDOWED, R.string.gesture_double_tap),
                            toggle(PreferenceKeys.GESTURE_LONG_PRESS_WINDOWED, R.string.gesture_long_press_speed),
                            toggle(PreferenceKeys.GESTURE_BRIGHTNESS_WINDOWED, R.string.brightness),
                            toggle(PreferenceKeys.GESTURE_VOLUME_WINDOWED, R.string.volume),
                            toggle(PreferenceKeys.GESTURE_SEEK_WINDOWED, R.string.gesture_seek),
                            toggle(PreferenceKeys.GESTURE_FULLSCREEN_WINDOWED, R.string.gesture_fullscreen_swipe),
                        ),
                    ),
                    group(
                        id = "gesture_fullscreen",
                        title = R.string.enable_in_fullscreen,
                        children = listOf(
                            toggle(PreferenceKeys.GESTURE_TAP_FULLSCREEN, R.string.gesture_single_tap),
                            toggle(PreferenceKeys.GESTURE_DOUBLE_TAP_FULLSCREEN, R.string.gesture_double_tap),
                            toggle(PreferenceKeys.GESTURE_LONG_PRESS_FULLSCREEN, R.string.gesture_long_press_speed),
                            toggle(PreferenceKeys.GESTURE_BRIGHTNESS_FULLSCREEN, R.string.brightness),
                            toggle(PreferenceKeys.GESTURE_VOLUME_FULLSCREEN, R.string.volume),
                            toggle(PreferenceKeys.GESTURE_SEEK_FULLSCREEN, R.string.gesture_seek),
                            toggle(PreferenceKeys.GESTURE_FULLSCREEN_FULLSCREEN, R.string.gesture_fullscreen_swipe),
                        ),
                    ),
                ),
            ),
            group(
                id = "background",
                title = R.string.background_mini_player,
                icon = R.drawable.ic_pip,
                children = listOfNotNull(
                    if (pipSupported) toggle(PreferenceKeys.ENABLE_PIP, R.string.pip) else null,
                    toggle(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER, R.string.in_app_mini_player),
                    toggle(PreferenceKeys.ENABLE_BACKGROUND_PLAY, R.string.background_play),
                ),
            ),
            group(
                id = "sponsorblock",
                title = R.string.sponsorblock,
                icon = R.drawable.ic_block,
                children = listOf(
                    toggle(PreferenceKeys.SKIP_SPONSORS, R.string.skip_sponsors),
                    toggle(PreferenceKeys.SKIP_SELF_PROMO, R.string.skip_sponsors_selfpromo),
                    toggle(PreferenceKeys.SKIP_INTERACTION, R.string.skip_sponsors_interaction),
                    toggle(PreferenceKeys.SKIP_INTRO, R.string.skip_sponsors_intro),
                    toggle(PreferenceKeys.SKIP_OUTRO, R.string.skip_sponsors_outro),
                    toggle(PreferenceKeys.SKIP_PREVIEW, R.string.skip_sponsors_preview),
                    toggle(PreferenceKeys.SKIP_MUSIC_OFFTOPIC, R.string.skip_sponsors_music_offtopic),
                    toggle(PreferenceKeys.SKIP_FILLER, R.string.skip_sponsors_filler),
                    toggle(PreferenceKeys.SKIP_POI_HIGHLIGHT, R.string.skip_sponsors_highlight),
                    toggle(PreferenceKeys.SPONSOR_COUNTDOWN, R.string.sponsor_countdown),
                ),
            ),
            group(
                id = "dearrow",
                title = R.string.dearrow,
                icon = R.drawable.ic_play,
                children = listOf(
                    toggle(PreferenceKeys.DEARROW_TITLES, R.string.dearrow_replace_titles,
                        R.string.dearrow_titles_summary),
                    toggle(PreferenceKeys.DEARROW_THUMBNAILS, R.string.dearrow_replace_thumbnails,
                        R.string.dearrow_thumbnails_summary),
                ),
            ),
            nav(
                id = NAV_DATA,
                title = R.string.settings_backup_restore,
                icon = R.drawable.ic_backup_restore,
            ),
            nav(
                id = NAV_DOWNLOADS,
                title = R.string.downloads,
                icon = R.drawable.ic_download,
            ),
        )

        const val NAV_DATA = "data"
        const val NAV_DOWNLOADS = "downloads"

        fun group(
            id: String,
            @StringRes title: Int,
            @DrawableRes icon: Int = 0,
            children: List<Extension>,
        ): Extension = Extension(id = id, title = title, icon = icon, children = children)

        fun toggle(
            key: String,
            @StringRes title: Int,
            @StringRes summary: Int = 0,
        ): Extension =
            Extension(id = key, key = key, title = title, summary = summary, kind = ExtensionKind.TOGGLE)

        fun nav(
            id: String,
            @StringRes title: Int,
            @DrawableRes icon: Int = 0,
        ): Extension = Extension(id = id, title = title, icon = icon, kind = ExtensionKind.NAV)
    }
}
