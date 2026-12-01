package com.hhst.youtubelite.music

import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.music.presentation.MusicPlayback
import com.hhst.youtubelite.player.MemJsonCache
import com.hhst.youtubelite.player.QueueRepository
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import com.hhst.youtubelite.player.QueueItem

@OptIn(ExperimentalCoroutinesApi::class)
class MusicPlaybackTest {
    private val first = MusicEntry(MusicKind.SONG, "First", "abcdefghijk").queueItem("first")!!
    private val second = MusicEntry(MusicKind.SONG, "Second", "lmnopqrstuv").queueItem("second")!!

    @Test fun radioContinuesWithRepeatedOccurrencesAndMissingLyricsLeaveRelatedUsable() = runTest {
        val repository = Tracks()
        val queue = QueueRepository(MemJsonCache())
        queue.replace(listOf(first)); queue.select(first.entryId)
        val playback = MusicPlayback(repository, queue, this) { 1L }
        playback.begin(true, radio = true)
        playback.open(first)
        advanceUntilIdle()
        assertEquals(listOf("first", "second"), queue.state.value.items.map { it.entryId })
        assertTrue(playback.state.value.lyricsFailed)
        assertNotNull(playback.state.value.related)
        var ready = false
        playback.extend { ready = true }
        advanceUntilIdle()
        assertTrue(ready)
        assertEquals(listOf(first.videoId, second.videoId, first.videoId), queue.state.value.items.map { it.videoId })
        assertEquals(3, queue.state.value.items.map { it.entryId }.distinct().size)
    }

    @Test fun switchingTracksCancelsPendingDetailsAndResetRetiresTheProgram() = runTest {
        val pending = CompletableDeferred<MusicTrack>()
        val repository = Tracks(pending)
        val queue = QueueRepository(MemJsonCache())
        queue.replace(listOf(first, second))
        val playback = MusicPlayback(repository, queue, this) { 1L }
        playback.open(first)
        runCurrent()
        playback.open(second)
        advanceUntilIdle()
        pending.complete(MusicTrack("old", listOf(first), listOf(MusicEntry(MusicKind.VIDEO, "Old MV", "12345678901")), null))
        advanceUntilIdle()
        assertEquals(second.entryId, playback.state.value.item?.entryId)
        assertTrue(playback.state.value.alternatives.isEmpty())
        playback.reset()
        assertNull(playback.state.value.item)
        var continued = false
        playback.extend { continued = true }
        advanceUntilIdle()
        assertFalse(continued)
    }

    @Test fun aCompletedAlbumStartsServerRadioAndManualSelectionCancelsPendingContinuation() = runTest {
        val pending = CompletableDeferred<MusicTrack>()
        val repository = Tracks(queuePage = pending)
        val queue = QueueRepository(MemJsonCache())
        queue.replace(listOf(first)); queue.select(first.entryId)
        val playback = MusicPlayback(repository, queue, this) { 1L }
        playback.begin(false)
        playback.open(first)
        advanceUntilIdle()
        playback.extend {}
        advanceUntilIdle()
        assertEquals(listOf(first.videoId, second.videoId), queue.state.value.items.map { it.videoId })
        var continued = false
        playback.extend { continued = true }
        runCurrent()
        playback.open(second)
        pending.complete(MusicTrack("obsolete", listOf(first.copy(entryId = "obsolete")), emptyList(), null))
        advanceUntilIdle()
        assertFalse(continued)
        assertEquals(2, queue.state.value.items.size)
    }

    @Test fun restoredAndSwitchedMusicHonorAutoplayWhileExplicitRadioContinues() = runTest {
        var autoplay = false
        val queue = QueueRepository(MemJsonCache())
        queue.replace(listOf(first)); queue.select(first.entryId)
        val playback = MusicPlayback(Tracks(), queue, this, { autoplay }) { 1L }
        playback.open(first)
        advanceUntilIdle()
        assertFalse(playback.canExtend())
        autoplay = true
        assertTrue(playback.canExtend())
        playback.reset()
        playback.open(second)
        advanceUntilIdle()
        assertTrue(playback.canExtend())
        autoplay = false
        playback.begin(false, radio = true)
        assertTrue(playback.canExtend())
        playback.reset()
        playback.open(first)
        assertFalse(playback.canExtend())
    }

    @Test fun clearingTheQueueRetiresAnInFlightSeedWithoutClearingTrackDetails() = runTest {
        val pending = CompletableDeferred<MusicTrack>()
        val queue = QueueRepository(MemJsonCache()).apply { replace(listOf(first)); select(first.entryId) }
        val playback = MusicPlayback(Tracks(pending), queue, this) { 1L }
        playback.begin(seedQueue = true)
        playback.open(first)
        runCurrent()

        playback.cancelQueueRequests()
        queue.clear()
        pending.complete(MusicTrack("details", listOf(first, second), emptyList(), "next"))
        advanceUntilIdle()

        assertTrue(queue.state.value.items.isEmpty())
        assertFalse(playback.canExtend())
        assertNotNull(playback.state.value.related)
    }

    @Test fun lyricRetryKeepsLoadedRelatedAndUnsupportedEndsWithoutRetry() = runTest {
        val queue = QueueRepository(MemJsonCache())
        val related = MusicPage(sections = listOf(MusicSection("Related", emptyList())))
        val lyrics = MusicLyrics("First line", null, listOf(LyricLine("First line", 500, null)))
        var attempts = 0
        var relatedReads = 0
        val repository = object : MusicRepository by Tracks() {
            override suspend fun lyrics(track: String): MusicLyrics = when (++attempts) {
                1 -> error("Temporary failure")
                2 -> lyrics
                else -> throw RequestException(RequestError(RequestFailure.UNSUPPORTED, "music_lyrics_unavailable"))
            }

            override suspend fun related(track: String): MusicPage {
                relatedReads++
                return related
            }
        }
        val playback = MusicPlayback(repository, queue, this) { 1L }
        playback.open(first)
        advanceUntilIdle()
        assertTrue(playback.state.value.lyricsFailed)
        assertFalse(playback.state.value.lyricsLoading)

        playback.retryLyrics()
        advanceUntilIdle()
        assertEquals(lyrics, playback.state.value.lyrics)
        assertSame(related, playback.state.value.related)
        assertEquals(1, relatedReads)

        playback.open(second)
        advanceUntilIdle()
        assertNull(playback.state.value.lyrics)
        assertFalse(playback.state.value.lyricsFailed)
        assertFalse(playback.state.value.lyricsLoading)
    }

    @Test fun blankArtistsLeaveQueueAuthorNullAndTrackDetailsEnrichAuthor() = runTest {
        val sparseEntry = MusicEntry(MusicKind.SONG, "Special Dust", "sp3c1alDust")
        val sparseQueueItem = sparseEntry.queueItem("sparse")!!
        assertNull(sparseQueueItem.author)

        val queue = QueueRepository(MemJsonCache())
        queue.replace(listOf(sparseQueueItem))
        queue.select(sparseQueueItem.entryId)
        val enrichedArtist = listOf(MusicArtist("WENDY", "UCwendy123"))
        val repository = object : MusicRepository {
            override suspend fun track(videoId: String, playlistId: String?) = MusicTrack(
                videoId,
                listOf(sparseQueueItem.copy(
                    author = "WENDY",
                    music = sparseQueueItem.music?.copy(artists = enrichedArtist),
                )),
                emptyList(),
                null,
            )
            override suspend fun radio(videoId: String) = track(videoId, null)
            override suspend fun nextQueue(cursor: String) = track("", null)
            override suspend fun lyrics(track: String) = MusicLyrics("", null)
            override suspend fun related(track: String) = MusicPage()
            override suspend fun page(request: MusicRequest) = error("unused")
            override suspend fun next(cursor: String) = error("unused")
            override suspend fun filter(key: String) = error("unused")
            override suspend fun search(query: String, kind: MusicKind?) = error("unused")
            override suspend fun suggestions(query: String) = emptyList<String>()
            override suspend fun perform(key: String) = Unit
        }
        val playback = MusicPlayback(repository, queue, this) { 1L }
        playback.open(sparseQueueItem)
        advanceUntilIdle()

        assertEquals("WENDY", playback.state.value.item?.author)
        assertEquals(enrichedArtist, playback.state.value.item?.music?.artists)
        assertEquals("WENDY", queue.state.value.items.first().author)
    }

    @Test fun retainingAPlainVideoRetiresMusicReadsWithoutLoadingItAsASong() = runTest {
        val pending = CompletableDeferred<MusicTrack>()
        val queue = QueueRepository(MemJsonCache())
        val plain = QueueItem("plainvideo1", title = "Video", entryId = "plain")
        queue.startProgram(listOf(first, plain, second), first.entryId)
        val playback = MusicPlayback(Tracks(pending), queue, this) { 1L }
        playback.begin(seedQueue = true)
        playback.open(first)
        runCurrent()
        queue.select(plain.entryId)
        playback.open(plain, keepPlainVideo = true)
        advanceUntilIdle()
        assertEquals(plain, playback.state.value.item)
        assertFalse(playback.state.value.loading)
        assertFalse(playback.state.value.failed)
        assertFalse(playback.canExtend())
        assertTrue(playback.state.value.alternatives.isEmpty())
        pending.complete(MusicTrack("stale", listOf(first), listOf(MusicEntry(MusicKind.VIDEO, "Stale", first.videoId)), null))
        advanceUntilIdle()
        assertEquals(plain, playback.state.value.item)
        assertTrue(playback.state.value.alternatives.isEmpty())
        playback.open(second)
        advanceUntilIdle()
        assertEquals(second.entryId, playback.state.value.item?.entryId)
        playback.open(null)
        assertNull(playback.state.value.item)
    }

    @Test fun lazyExtrasDeferLyricsAndRelatedUntilRequested() = runTest {
        var lyricsCalls = 0
        var relatedCalls = 0
        val repository = object : MusicRepository by Tracks() {
            override suspend fun lyrics(track: String): MusicLyrics {
                lyricsCalls++
                return MusicLyrics("Line", null)
            }
            override suspend fun related(track: String): MusicPage {
                relatedCalls++
                return MusicPage(sections = listOf(MusicSection("Related", emptyList())))
            }
        }
        val queue = QueueRepository(MemJsonCache()).apply { replace(listOf(first)); select(first.entryId) }
        val playback = MusicPlayback(repository, queue, this, autoLoadExtras = false) { 1L }
        playback.open(first)
        advanceUntilIdle()
        assertEquals(0, lyricsCalls)
        assertEquals(0, relatedCalls)
        playback.ensureLyrics()
        advanceUntilIdle()
        assertEquals(1, lyricsCalls)
        assertEquals(0, relatedCalls)
        playback.ensureRelated()
        advanceUntilIdle()
        assertEquals(1, lyricsCalls)
        assertEquals(1, relatedCalls)
    }

    private inner class Tracks(private val pending: CompletableDeferred<MusicTrack>? = null,
        private val queuePage: CompletableDeferred<MusicTrack>? = null) : MusicRepository {
        override suspend fun track(videoId: String, playlistId: String?) =
            if (videoId == first.videoId && pending != null) pending.await() else MusicTrack(videoId, listOf(second), emptyList(), null)
        override suspend fun radio(videoId: String) = MusicTrack("radio", listOf(first, second), emptyList(), "more")
        override suspend fun nextQueue(cursor: String) = queuePage?.await() ?: MusicTrack("next", listOf(first.copy(entryId = "third")), emptyList(), null)
        override suspend fun lyrics(track: String): MusicLyrics = error("Lyrics unavailable")
        override suspend fun related(track: String) = MusicPage(sections = listOf(MusicSection("Related", emptyList())))
        override suspend fun page(request: MusicRequest) = error("unused")
        override suspend fun next(cursor: String) = error("unused")
        override suspend fun filter(key: String) = error("unused")
        override suspend fun search(query: String, kind: MusicKind?) = error("unused")
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun perform(key: String) = Unit
    }
}
