package com.hhst.youtubelite.music

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSearchRepository
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.hhst.youtubelite.data.media.PreferencesAuthStore
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.search.domain.SearchFilters
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class MusicNetworkAndroidTest {
    @Test fun smile2SearchSourcesReportTheirOwnResults() = runBlocking<Unit>(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("network") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MediaSession.initialize(MemoryAuthStore())
        try {
            withTimeout(120_000) {
                val sources = GlobalContext.get().get<ContentRepositories>()
                suspend fun search(read: suspend () -> Int): String = try {
                    "ok (${read()} results)"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: RequestException) {
                    "${error.failure.kind}/${error.failure.code}"
                }
                val youtube = search {
                    val page = MediaSearchRepository(sources.client).search("smile2", SearchFilters())
                    page.results.size + page.channels.size + page.playlists.size + page.shorts.size
                }
                val music = search { sources.music.search("smile2").entries.size }
                val summary = "smile2 initial search: YouTube=$youtube, Music=$music"
                Log.i("LitubeMusicCheck", summary)
                assertTrue(summary, listOf(youtube, music).all { it.startsWith("ok") && it != "ok (0 results)" })
            }
        } finally {
            MediaSession.initialize(PreferencesAuthStore(context))
        }
    }

    @Test fun sampleTrackReportsServerLyricTimingAvailability() = runBlocking<Unit>(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("network") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MediaSession.initialize(MemoryAuthStore())
        try {
            withTimeout(90_000) {
                val music = GlobalContext.get().get<ContentRepositories>().music
                val song = music.search("I Took A Pill In Ibiza Seeb Remix Mike Posner", MusicKind.SONG)
                    .entries.first { it.kind == MusicKind.SONG && it.available && it.videoId != null }
                val track = music.track(requireNotNull(song.videoId), song.playlistId)
                val lyrics = music.lyrics(track.key)
                Log.i("LitubeMusicCheck", "Sample track: ${lyrics.lines.size} timed cues")
                assertTrue(lyrics.text.isNotBlank())
                assertTrue(lyrics.lines.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
            }
        } finally {
            MediaSession.initialize(PreferencesAuthStore(context))
        }
    }

    @Test fun productionMusicBrowseSearchAndTrackKeepRealIdentities() = runBlocking<Unit>(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("network") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MediaSession.initialize(MemoryAuthStore())
        try { withTimeout(120_000) {
            val music = GlobalContext.get().get<ContentRepositories>().music
            val explore = music.page(MusicRequest("FEmusic_explore"))
            assertTrue("Explore must contain server results", explore.entries.isNotEmpty())
            val songs = music.search("Bach", MusicKind.SONG)
            val song = songs.entries.first { it.kind == MusicKind.SONG && it.available && it.videoId != null }
            assertTrue(song.videoId!!.matches(Regex("[A-Za-z0-9_-]{11}")))
            val track = music.track(song.videoId, song.playlistId)
            assertTrue(track.items.any { it.videoId == song.videoId })
            assertTrue(track.items.all { it.music != null })
            val album = explore.entries.firstOrNull { it.kind == MusicKind.ALBUM && it.browseId != null }
            if (album != null) assertTrue(music.page(MusicRequest(album.browseId!!)).entries.any { it.videoId != null })
            val podcasts = music.search("science", MusicKind.PODCAST)
            assertTrue(podcasts.entries.any { it.kind == MusicKind.PODCAST })
        } } finally { MediaSession.initialize(PreferencesAuthStore(context)) }
    }
}
