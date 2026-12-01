package com.hhst.youtubelite.player.engine

import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.domain.MusicKind

/** Content intent stays the same when its output switches between audio and video. */
internal enum class PlaybackContentKind(
    val positionPreference: String?,
    val speedPreference: String?,
    val speedCacheKey: String,
) {
    VIDEO(PreferenceKeys.REMEMBER_LAST_POSITION, PreferenceKeys.REMEMBER_PLAYBACK_SPEED, "player:speed"),
    MUSIC(PreferenceKeys.REMEMBER_MUSIC_POSITION, PreferenceKeys.REMEMBER_MUSIC_SPEED, "player:music_speed"),
    PODCAST(PreferenceKeys.REMEMBER_PODCAST_POSITION, PreferenceKeys.REMEMBER_PODCAST_SPEED, "player:podcast_speed"),
    SHORTS(null, null, ""),
    ;

    companion object {
        fun from(music: MusicKind?, shorts: Boolean = false): PlaybackContentKind = when {
            shorts -> SHORTS
            music == MusicKind.PODCAST || music == MusicKind.EPISODE -> PODCAST
            music != null -> MUSIC
            else -> VIDEO
        }
    }
}
