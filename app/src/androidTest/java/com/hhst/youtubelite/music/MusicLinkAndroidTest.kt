package com.hhst.youtubelite.music

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.music.domain.MusicPage
import com.hhst.youtubelite.music.domain.MusicRepository
import com.hhst.youtubelite.music.domain.MusicRequest
import com.hhst.youtubelite.music.domain.MusicTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicLinkAndroidTest {
    @Test fun recentLinkWinsAndItsResultIsConsumedOnce() = runBlocking {
        val repository = Links()
        val model = withContext(Dispatchers.Main) { MusicLinkViewModel(repository, SavedStateHandle()) { 1L } }
        try {
            withContext(Dispatchers.Main) { model.open(link(FIRST, 9)) }
            assertEquals(FIRST, withTimeout(5_000) { repository.started.receive() })
            withContext(Dispatchers.Main) { model.open(link(SECOND, 0)) }
            val resolved = withTimeout(5_000) { model.result.filterNotNull().first() }
            repository.firstTrack.complete(MusicTrack("first", emptyList(), emptyList(), null))
            assertEquals(SECOND, resolved.videoId)
            assertEquals(0L, resolved.seconds)
            withContext(Dispatchers.Main) {
                assertTrue(model.consume(resolved))
                assertFalse(model.consume(resolved))
            }
        } finally {
            withContext(Dispatchers.Main) { model.cancel() }
        }
    }

    @Test fun savedPendingLinkStartsAgainWithItsOffsetAndPlaylist() = runBlocking {
        val repository = Links()
        val state = SavedStateHandle()
        val restored = withContext(Dispatchers.Main) {
            val original = MusicLinkViewModel(repository, state) { 1L }
            original.open(link(FIRST, 19).apply { putString("music_playlist", "PLsaved") })
            val pending = state.keys().associateWith { state.get<Bundle>(it) }
            original.cancel()
            MusicLinkViewModel(repository, SavedStateHandle(pending)) { 1L }
        }
        try {
            repository.firstTrack.complete(MusicTrack("first", emptyList(), emptyList(), null))
            val resolved = withTimeout(5_000) { restored.result.filterNotNull().first() }
            assertEquals(FIRST, resolved.videoId)
            assertEquals("PLsaved", resolved.playlistId)
            assertEquals(19L, resolved.seconds)
        } finally {
            withContext(Dispatchers.Main) { restored.cancel() }
        }
    }

    private fun link(id: String, seconds: Long) = Bundle().apply {
        putString("music_video", id)
        putLong("music_seconds", seconds)
    }

    private class Links : MusicRepository {
        val started = Channel<String>(Channel.UNLIMITED)
        val firstTrack = CompletableDeferred<MusicTrack>()

        override suspend fun track(videoId: String, playlistId: String?): MusicTrack {
            started.send(videoId)
            return if (videoId == FIRST) firstTrack.await() else MusicTrack("second", emptyList(), emptyList(), null)
        }

        override suspend fun page(request: MusicRequest): MusicPage = error("unused")
        override suspend fun next(cursor: String) = error("unused")
        override suspend fun filter(key: String) = error("unused")
        override suspend fun search(query: String, kind: MusicKind?) = error("unused")
        override suspend fun suggestions(query: String) = error("unused")
        override suspend fun radio(videoId: String) = error("unused")
        override suspend fun nextQueue(cursor: String) = error("unused")
        override suspend fun lyrics(track: String) = error("unused")
        override suspend fun related(track: String) = error("unused")
        override suspend fun perform(key: String): Unit = error("unused")
    }

    private companion object {
        const val FIRST = "abcdefghijk"
        const val SECOND = "lmnopqrstuv"
    }
}
