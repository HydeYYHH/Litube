package com.hhst.youtubelite.music

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hhst.youtubelite.music.domain.MusicRepository
import com.hhst.youtubelite.music.domain.MusicTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class MusicLinkViewModel(
    private val repository: MusicRepository,
    private val savedState: SavedStateHandle,
    private val generation: () -> Long,
) : ViewModel() {
    data class Result(
        val videoId: String,
        val playlistId: String?,
        val seconds: Long?,
        val track: MusicTrack?,
        val error: Exception?,
    )

    private val _result = MutableStateFlow<Result?>(null)
    val result = _result.asStateFlow()
    private var pending: Job? = null
    private var revision = 0

    init {
        savedState.get<Bundle>(PENDING)?.let(::open)
    }

    fun open(request: Bundle) {
        val id = request.getString("music_video") ?: return
        val playlistId = request.getString("music_playlist")
        val seconds = request.getLong("music_seconds", -1L).takeIf { it >= 0 }
        cancel()
        savedState[PENDING] = Bundle().apply {
            putString("music_video", id)
            putString("music_playlist", playlistId)
            seconds?.let { putLong("music_seconds", it) }
        }
        val current = revision
        val owner = generation()
        pending = viewModelScope.launch {
            val resolved = try {
                Result(id, playlistId, seconds, repository.track(id, playlistId), null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result(id, playlistId, seconds, null, error)
            }
            if (revision == current && generation() == owner) _result.value = resolved
        }
    }

    fun consume(result: Result): Boolean {
        if (_result.value !== result) return false
        cancel()
        return true
    }

    fun cancel() {
        revision++
        pending?.cancel()
        savedState.remove<Bundle>(PENDING)
        _result.value = null
    }

    private companion object {
        const val PENDING = "pending_music_link"
    }
}
