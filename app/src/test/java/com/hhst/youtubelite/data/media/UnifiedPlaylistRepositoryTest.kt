package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.music.domain.MusicArtist
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.music.domain.MusicLyrics
import com.hhst.youtubelite.music.domain.MusicPage
import com.hhst.youtubelite.music.domain.MusicRepository
import com.hhst.youtubelite.music.domain.MusicRequest
import com.hhst.youtubelite.music.domain.MusicSection
import com.hhst.youtubelite.music.domain.MusicTrack
import com.hhst.youtubelite.playlist.domain.PlaylistEntry
import com.hhst.youtubelite.playlist.domain.PlaylistPage
import com.hhst.youtubelite.playlist.domain.PlaylistRepository
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class UnifiedPlaylistRepositoryTest {
    @Before
    fun setup() {
        MediaSession.initialize(MemoryAuthStore())
    }

    @After
    fun cleanup() {
        MediaSession.initialize(MemoryAuthStore())
    }

    @Test
    fun watchLaterSkipsInvalidVlWlBrowseAndEnrichesKnownAndTopicTracks() = runTest {
        val local = LocalLibraryStore(MemoryAuthStore())
        local.rememberMusic(
            MusicEntry(
                kind = MusicKind.SONG,
                title = "Known Song",
                videoId = "vid_known",
                artists = listOf(MusicArtist("Artist One", "UC1")),
            ),
        )
        val requestedBrowseIds = mutableListOf<String>()
        val repo = UnifiedPlaylistRepository(
            videos = FakePlaylistRepo(
                listOf(
                    entry("vid_known", "Regular Channel", "https://i.ytimg.com/vi/a/hqdefault.jpg"),
                    entry("vid_topic", "Red Velvet - Topic", "https://i.ytimg.com/vi/b/hqdefault.jpg"),
                    entry("vid_ytm", "Artist Two", "https://lh3.googleusercontent.com/cover"),
                    entry("vid_video", "Tech Talk", "https://i.ytimg.com/vi/c/hqdefault.jpg"),
                ),
            ),
            music = RecordingMusicRepo(requestedBrowseIds, emptyList()),
            local = local,
        )

        val page = repo.playlist("WL")!!

        assertFalse("WL must never be queried as VLWL", requestedBrowseIds.contains("VLWL"))
        assertEquals(emptyList<String>(), requestedBrowseIds)
        assertEquals(MusicKind.SONG, page.entries[0].music?.kind)
        assertEquals(MusicKind.SONG, page.entries[1].music?.kind)
        assertEquals(listOf("Red Velvet"), page.entries[1].music?.artists?.map { it.title })
        assertEquals(MusicKind.SONG, page.entries[2].music?.kind)
        assertNull(page.entries[3].music)
    }

    @Test
    fun retainsMusicVideoEntriesAndDoesNotDoublePrefixVlPlaylistIds() = runTest {
        val local = LocalLibraryStore(MemoryAuthStore())
        val requestedBrowseIds = mutableListOf<String>()
        val musicPageEntries = listOf(
            MusicEntry(
                kind = MusicKind.VIDEO,
                title = "Live Performance MV",
                videoId = "vid_mv",
                artists = listOf(MusicArtist("Group", "UCgroup")),
            ),
        )
        val repo = UnifiedPlaylistRepository(
            videos = FakePlaylistRepo(
                listOf(entry("vid_mv", "Official Channel", "https://i.ytimg.com/vi/mv/hqdefault.jpg")),
            ),
            music = RecordingMusicRepo(requestedBrowseIds, musicPageEntries),
            local = local,
        )

        val alreadyPrefixed = repo.playlist("VLPL_custom")!!
        val unprefixed = repo.playlist("PL_custom")!!

        assertEquals(listOf("VLPL_custom", "VLPL_custom"), requestedBrowseIds)
        assertNotNull(alreadyPrefixed.entries.single().music)
        assertEquals(MusicKind.VIDEO, unprefixed.entries.single().music?.kind)
    }

    private fun entry(videoId: String, channel: String, artwork: String) = PlaylistEntry(
        id = "e_$videoId",
        videoId = videoId,
        title = "Title $videoId",
        channel = channel,
        channelId = "UC_$videoId",
        artwork = artwork,
        duration = "3:20",
        views = "10K views",
        age = "1 day ago",
    )

    private class FakePlaylistRepo(private val items: List<PlaylistEntry>) : PlaylistRepository {
        override suspend fun playlist(id: String) = PlaylistPage(
            summary = PlaylistSummary(id, "List", "Owner", "UCowner", items.size, "", "", null),
            description = "",
            entries = items,
            nextKey = null,
        )
    }

    private class RecordingMusicRepo(
        private val browseIds: MutableList<String>,
        private val entries: List<MusicEntry>,
    ) : MusicRepository {
        override suspend fun page(request: MusicRequest): MusicPage {
            browseIds += request.browseId
            return MusicPage(sections = listOf(MusicSection("", entries)))
        }

        override suspend fun next(cursor: String) = MusicPage()
        override suspend fun filter(key: String) = MusicPage()
        override suspend fun search(query: String, kind: MusicKind?) = MusicPage()
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun track(videoId: String, playlistId: String?) = error("unused")
        override suspend fun radio(videoId: String) = error("unused")
        override suspend fun nextQueue(cursor: String) = error("unused")
        override suspend fun lyrics(track: String) = MusicLyrics("", null)
        override suspend fun related(track: String) = MusicPage()
        override suspend fun perform(key: String) = Unit
    }
}
