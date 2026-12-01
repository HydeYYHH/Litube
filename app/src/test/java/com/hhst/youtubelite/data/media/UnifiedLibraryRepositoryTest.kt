package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.library.data.FixtureLibraryRepository
import com.hhst.youtubelite.library.domain.YouPage
import com.hhst.youtubelite.music.domain.*
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test

class UnifiedLibraryRepositoryTest {
    @Before fun setup() { MediaSession.initialize(MemoryAuthStore()) }
    @After fun cleanup() { MediaSession.initialize(MemoryAuthStore()) }

    @Test fun savedMusicAndFollowStateStayOnTheMusicLibraryPage() = runTest {
        val local = LocalLibraryStore(MemoryAuthStore())
        val album = MusicEntry(MusicKind.ALBUM, "Saved album", browseId = "MPRE_album")
        val artist = MusicEntry(MusicKind.ARTIST, "Artist", browseId = "UC_artist")
        local.saveMusic(album, true); local.saveMusic(artist, true)
        val music = MusicLibraryRepository(UnavailableMusic(), local)
        val repository = UnifiedLibraryRepository(FixtureLibraryRepository(), music)
        val you = repository.you()
        assertTrue(you.history.isNotEmpty())
        val library = music.page(MusicRequest("FEmusic_library_landing"))
        assertEquals(listOf(album.key, artist.key), library.entries.map { it.key })
        music.perform(library.entries.first { it.key == artist.key }.commands.single().key)
        assertEquals(listOf(album.key), music.page(MusicRequest("FEmusic_library_landing")).entries.map { it.key })
        assertEquals(you.history, repository.you().history)
    }

    @Test fun aDeviceYouPageDoesNotRequestAnUndisplayedRemoteMusicShelf() = runTest {
        val videos = FixtureLibraryRepository()
        val expected: YouPage = videos.you()
        var requests = 0
        val music = object : MusicRepository by UnavailableMusic() {
            override suspend fun page(request: MusicRequest): MusicPage { requests++; error("Not needed") }
        }
        val you = UnifiedLibraryRepository(videos, music).you()
        assertEquals(expected.history, you.history)
        assertEquals(expected.playlists, you.playlists)
        assertFalse(you.historyFailed)
        assertEquals(0, requests)
    }

    @Test fun theAccountYouPageStillReadsAndMergesVisibleMusicHistory() = runTest {
        signInTestAccount()
        val requests = mutableListOf<MusicRequest>()
        val music = object : MusicRepository by UnavailableMusic() {
            override suspend fun page(request: MusicRequest): MusicPage {
                requests += request
                return MusicPage(sections = listOf(MusicSection("Today", listOf(
                    MusicEntry(MusicKind.SONG, "Played song", "abcdefghijk")))))
            }
        }
        val videos = FixtureLibraryRepository()
        val you = UnifiedLibraryRepository(videos, music).you()
        assertEquals(listOf(MusicRequest(library = "HISTORY")), requests)
        assertTrue(you.history.any { it.videoId == "abcdefghijk" && it.music != null })
        assertTrue(you.history.containsAll(videos.you().history))
        assertFalse(you.historyFailed)
    }

    @Test fun aFailedVisibleMusicHistoryKeepsVideoHistoryAndItsLocalRetry() = runTest {
        signInTestAccount()
        val videos = FixtureLibraryRepository()
        val you = UnifiedLibraryRepository(videos, UnavailableMusic()).you()
        assertEquals(videos.you().history, you.history)
        assertEquals(videos.you().playlists, you.playlists)
        assertTrue(you.historyFailed)
    }

    @Test fun replayedDeviceCommandKeepsItsOriginallyRequestedState() = runTest {
        val song = MusicEntry(MusicKind.SONG, "Song", "abcdefghijk")
        val local = LocalLibraryStore(MemoryAuthStore())
        val remote = object : MusicRepository by UnavailableMusic() {
            override suspend fun search(query: String, kind: MusicKind?) = MusicPage(
                sections = listOf(MusicSection("Songs", listOf(song))),
            )
        }
        val music = MusicLibraryRepository(remote, local)
        val save = music.search("song").entries.single().commands.single()
        music.perform(save.key)
        music.perform(save.key)
        assertEquals(listOf(song.key), local.savedMusic().map { it.key })
        val remove = music.search("song").entries.single().commands.single()
        assertTrue(remove.selected)
        assertEquals("Remove from library", remove.title)
        music.perform(remove.key)
        music.perform(remove.key)
        assertTrue(local.savedMusic().isEmpty())
    }

    private class UnavailableMusic : MusicRepository {
        override suspend fun page(request: MusicRequest): MusicPage = error("Offline")
        override suspend fun next(cursor: String): MusicPage = error("unused")
        override suspend fun filter(key: String): MusicPage = error("unused")
        override suspend fun search(query: String, kind: MusicKind?): MusicPage = error("unused")
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun track(videoId: String, playlistId: String?): MusicTrack = error("unused")
        override suspend fun radio(videoId: String): MusicTrack = error("unused")
        override suspend fun nextQueue(cursor: String): MusicTrack = error("unused")
        override suspend fun lyrics(track: String): MusicLyrics = error("unused")
        override suspend fun related(track: String): MusicPage = error("unused")
        override suspend fun perform(key: String) = Unit
    }
}
