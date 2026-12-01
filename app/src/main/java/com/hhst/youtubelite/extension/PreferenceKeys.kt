package com.hhst.youtubelite.extension

/** Preference keys and first-launch defaults. Strings keep the historical key layout. */
object PreferenceKeys {
    const val HAPTIC_STRENGTH = "haptic_strength"
    const val THEME_MODE = "theme_mode"
    const val APP_LANGUAGE = "app_language"
    const val FIRST_SCREEN = "first_screen"
    const val KEYWORD_FILTER_ENABLED = "keyword_filter_enabled"
    const val KEYWORD_FILTER_TERMS = "keyword_filter_terms"
    const val ENABLE_DISPLAY_DISLIKES = "enable_display_dislikes"
    const val ENABLE_HIDE_SHORTS = "enable_hide_shorts"
    const val AUTO_HIDE_NAVIGATION = "auto_hide_navigation"
    const val ONLINE_SEARCH_SUGGESTIONS = "online_search_suggestions"
    const val HIDE_RELATED_VIDEOS = "hide_related_videos"
    const val PRIVATE_BROWSING = "private_browsing"
    const val REMEMBER_QUALITY = "remember_quality"
    const val REMEMBER_PLAYBACK_SPEED = "remember_playback_speed"
    const val REMEMBER_LAST_POSITION = "remember_last_position"
    const val REMEMBER_MUSIC_POSITION = "remember_music_position"
    const val REMEMBER_PODCAST_POSITION = "remember_podcast_position"
    const val REMEMBER_MUSIC_SPEED = "remember_music_speed"
    const val REMEMBER_PODCAST_SPEED = "remember_podcast_speed"
    const val REMEMBER_AUDIO_QUALITY = "remember_audio_quality"
    const val REMEMBER_RESIZE_MODE = "remember_resize_mode"
    const val USE_ORIGINAL_TITLE = "use_original_title"

    const val MUSIC_AUDIO_ONLY = "music_audio_only"
    const val MUSIC_AUTOPLAY = "music_autoplay"
    const val ENABLE_AUTOPLAY = "enable_autoplay"
    const val ENABLE_BACKGROUND_PLAY = "enable_background_play"
    const val ENABLE_PIP = "enable_pip"
    const val ENABLE_IN_APP_MINI_PLAYER = "enable_in_app_mini_player"
    const val DATA_SAVER = "data_saver"
    const val CELLULAR_MAX_AUTO_HEIGHT = "cellular_max_auto_height"

    const val SKIP_SPONSORS = "skip_sponsors"
    const val SKIP_SELF_PROMO = "skip_self_promo"
    const val SKIP_INTERACTION = "skip_interaction"
    const val SKIP_INTRO = "skip_intro"
    const val SKIP_OUTRO = "skip_outro"
    const val SKIP_PREVIEW = "skip_preview"
    const val SKIP_MUSIC_OFFTOPIC = "skip_music_offtopic"
    const val SKIP_FILLER = "skip_filler"
    const val SKIP_POI_HIGHLIGHT = "skip_poi_highlight"
    const val SPONSOR_COUNTDOWN = "sponsor_countdown"

    const val DEARROW_TITLES = "dearrow_titles"
    const val DEARROW_THUMBNAILS = "dearrow_thumbnails"

    const val ENABLE_SHOW_LIKES = "enable_show_likes"

    /** Legacy master switch; only used to seed [GESTURE_KEYS]. */
    const val ENABLE_PLAYER_GESTURES = "enable_player_gestures"

    const val GESTURE_TAP_WINDOWED = "gesture_tap_windowed"
    const val GESTURE_TAP_FULLSCREEN = "gesture_tap_fullscreen"
    const val GESTURE_DOUBLE_TAP_WINDOWED = "gesture_double_tap_windowed"
    const val GESTURE_DOUBLE_TAP_FULLSCREEN = "gesture_double_tap_fullscreen"
    const val GESTURE_LONG_PRESS_WINDOWED = "gesture_long_press_windowed"
    const val GESTURE_LONG_PRESS_FULLSCREEN = "gesture_long_press_fullscreen"
    const val GESTURE_BRIGHTNESS_WINDOWED = "gesture_brightness_windowed"
    const val GESTURE_BRIGHTNESS_FULLSCREEN = "gesture_brightness_fullscreen"
    const val GESTURE_VOLUME_WINDOWED = "gesture_volume_windowed"
    const val GESTURE_VOLUME_FULLSCREEN = "gesture_volume_fullscreen"
    const val GESTURE_SEEK_WINDOWED = "gesture_seek_windowed"
    const val GESTURE_SEEK_FULLSCREEN = "gesture_seek_fullscreen"
    const val GESTURE_FULLSCREEN_WINDOWED = "gesture_fullscreen_windowed"
    const val GESTURE_FULLSCREEN_FULLSCREEN = "gesture_fullscreen_fullscreen"
    const val GESTURE_MINI_MOVE_RESIZE = "gesture_mini_move_resize"
    const val GESTURE_MINI_COLLAPSE = "gesture_mini_collapse"

    val GESTURE_KEYS: List<String> = listOf(
        GESTURE_TAP_WINDOWED,
        GESTURE_TAP_FULLSCREEN,
        GESTURE_DOUBLE_TAP_WINDOWED,
        GESTURE_DOUBLE_TAP_FULLSCREEN,
        GESTURE_LONG_PRESS_WINDOWED,
        GESTURE_LONG_PRESS_FULLSCREEN,
        GESTURE_BRIGHTNESS_WINDOWED,
        GESTURE_BRIGHTNESS_FULLSCREEN,
        GESTURE_VOLUME_WINDOWED,
        GESTURE_VOLUME_FULLSCREEN,
        GESTURE_SEEK_WINDOWED,
        GESTURE_SEEK_FULLSCREEN,
        GESTURE_FULLSCREEN_WINDOWED,
        GESTURE_FULLSCREEN_FULLSCREEN,
    )

    val DEFAULTS: Map<String, Boolean> = mapOf(
        KEYWORD_FILTER_ENABLED to false,
        ENABLE_DISPLAY_DISLIKES to true,
        ENABLE_SHOW_LIKES to true,
        ENABLE_HIDE_SHORTS to false,
        AUTO_HIDE_NAVIGATION to true,
        ONLINE_SEARCH_SUGGESTIONS to true,
        HIDE_RELATED_VIDEOS to false,
        PRIVATE_BROWSING to false,
        SKIP_SPONSORS to true,
        SKIP_SELF_PROMO to true,
        SKIP_INTERACTION to true,
        SKIP_INTRO to true,
        SKIP_OUTRO to true,
        SKIP_PREVIEW to true,
        SKIP_MUSIC_OFFTOPIC to true,
        SKIP_FILLER to true,
        SKIP_POI_HIGHLIGHT to true,
        SPONSOR_COUNTDOWN to true,
        DEARROW_TITLES to false,
        DEARROW_THUMBNAILS to false,
        REMEMBER_LAST_POSITION to true,
        REMEMBER_MUSIC_POSITION to false,
        REMEMBER_PODCAST_POSITION to true,
        REMEMBER_MUSIC_SPEED to false,
        REMEMBER_PODCAST_SPEED to true,
        REMEMBER_AUDIO_QUALITY to true,
        REMEMBER_QUALITY to true,
        ENABLE_BACKGROUND_PLAY to true,
        MUSIC_AUDIO_ONLY to true,
        MUSIC_AUTOPLAY to true,
        ENABLE_AUTOPLAY to true,
        ENABLE_PIP to true,
        ENABLE_IN_APP_MINI_PLAYER to true,
        DATA_SAVER to false,
        REMEMBER_RESIZE_MODE to false,
        REMEMBER_PLAYBACK_SPEED to false,
        USE_ORIGINAL_TITLE to false,
        GESTURE_TAP_WINDOWED to true,
        GESTURE_TAP_FULLSCREEN to true,
        GESTURE_DOUBLE_TAP_WINDOWED to true,
        GESTURE_DOUBLE_TAP_FULLSCREEN to true,
        GESTURE_LONG_PRESS_WINDOWED to true,
        GESTURE_LONG_PRESS_FULLSCREEN to true,
        GESTURE_BRIGHTNESS_WINDOWED to true,
        GESTURE_BRIGHTNESS_FULLSCREEN to true,
        GESTURE_VOLUME_WINDOWED to true,
        GESTURE_VOLUME_FULLSCREEN to true,
        GESTURE_SEEK_WINDOWED to true,
        GESTURE_SEEK_FULLSCREEN to true,
        GESTURE_FULLSCREEN_WINDOWED to true,
        GESTURE_FULLSCREEN_FULLSCREEN to true,
        GESTURE_MINI_MOVE_RESIZE to true,
        GESTURE_MINI_COLLAPSE to true,
    )
}
