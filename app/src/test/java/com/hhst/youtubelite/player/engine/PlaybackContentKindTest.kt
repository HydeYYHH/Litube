package com.hhst.youtubelite.player.engine

import com.hhst.youtubelite.music.domain.MusicKind
import org.junit.Assert.*
import org.junit.Test

class PlaybackContentKindTest {
    @Test fun songsAndMusicVideosShareMusicIntentWhileEpisodesStayPodcasts() {
        assertEquals(PlaybackContentKind.MUSIC, PlaybackContentKind.from(MusicKind.SONG))
        assertEquals(PlaybackContentKind.MUSIC, PlaybackContentKind.from(MusicKind.VIDEO))
        assertEquals(PlaybackContentKind.PODCAST, PlaybackContentKind.from(MusicKind.EPISODE))
        assertEquals(PlaybackContentKind.PODCAST, PlaybackContentKind.from(MusicKind.PODCAST))
        assertEquals(PlaybackContentKind.VIDEO, PlaybackContentKind.from(null))
    }

    @Test fun shortsStartFreshAndContentSpeedStoresDoNotOverlap() {
        for (kind in MusicKind.entries) assertEquals(PlaybackContentKind.SHORTS, PlaybackContentKind.from(kind, shorts = true))
        assertNull(PlaybackContentKind.SHORTS.positionPreference)
        assertNull(PlaybackContentKind.SHORTS.speedPreference)
        val content = listOf(PlaybackContentKind.VIDEO, PlaybackContentKind.MUSIC, PlaybackContentKind.PODCAST)
        assertEquals(3, content.map { it.speedCacheKey }.toSet().size)
        assertEquals(3, content.map { it.positionPreference }.toSet().size)
    }
}
