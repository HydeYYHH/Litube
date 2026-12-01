package com.hhst.youtubelite.music.presentation

import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicLyrics
import com.hhst.youtubelite.music.domain.MusicPage
import com.hhst.youtubelite.music.domain.MusicRepository
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.QueueOwner
import com.hhst.youtubelite.player.QueueRepository
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MusicPlaybackState(
    val item: QueueItem? = null,
    val loading: Boolean = false,
    val alternatives: List<MusicEntry> = emptyList(),
    val lyrics: MusicLyrics? = null,
    val lyricsLoading: Boolean = false,
    val lyricsFailed: Boolean = false,
    val related: MusicPage? = null,
    val relatedLoading: Boolean = false,
    val relatedFailed: Boolean = false,
    val relatedAppending: Boolean = false,
    val relatedAppendFailed: Boolean = false,
    val failed: Boolean = false,
    val extending: Boolean = false,
    val extensionFailed: Boolean = false,
)

class MusicPlayback(
    private val repository: MusicRepository,
    private val queue: QueueRepository,
    private val scope: CoroutineScope,
    private val autoplay: () -> Boolean = { true },
    private val autoLoadExtras: Boolean = true,
    private val generation: () -> Long,
) {
    private data class TrackRead(val epoch: Int, val generation: Long, val owner: QueueOwner)

    private val _state = MutableStateFlow(MusicPlaybackState())
    val state = _state.asStateFlow()
    private var details: Job? = null
    private var lyricsRead: Job? = null
    private var relatedRead: Job? = null
    private var relatedAppend: Job? = null
    private var extension: Job? = null
    private var epoch = 0
    private var queueEpoch = 0
    private var trackKey: String? = null
    private var lyricsRequested = false
    private var relatedRequested = false
    private var next: String? = null
    private var program = false
    private var radio = false
    private var seed = false
    private var exhausted = false
    private var queueRetired = false

    fun begin(seedQueue: Boolean, radio: Boolean = false) {
        retireTrackReads()
        cancelQueueRequests()
        program = true
        queueRetired = false
        this.radio = radio
        seed = seedQueue
        exhausted = false
        _state.value = MusicPlaybackState(item = state.value.item)
    }

    fun open(item: QueueItem?, forceReload: Boolean = false, keepPlainVideo: Boolean = false) {
        if (item?.music == null) {
            retireTrackReads()
            extension?.cancel()
            _state.value = MusicPlaybackState(item = item.takeIf { keepPlainVideo })
            return
        }
        val current = state.value
        if (!forceReload && current.item?.entryId == item.entryId &&
            current.item.videoId == item.videoId && !current.failed && trackKey != null
        ) return
        if (!forceReload && current.loading && current.item?.entryId == item.entryId &&
            current.item.videoId == item.videoId
        ) return

        if (!program && !queueRetired) {
            program = true
            exhausted = false
        }
        retireTrackReads()
        extension?.cancel()
        val request = currentRead()
        val queueRequest = queueEpoch
        val seedThisTrack = seed
        _state.value = MusicPlaybackState(item, loading = true, lyricsLoading = autoLoadExtras, relatedLoading = autoLoadExtras)
        details = scope.launch {
            try {
                val track = if (seedThisTrack && radio) repository.radio(item.videoId)
                else repository.track(item.videoId, item.music.playlistId)
                if (!isCurrent(request)) return@launch
                if (seedThisTrack && queueRequest == queueEpoch) {
                    seed = false
                    if (allowsRecommendations()) {
                        val index = track.items.indexOfFirst { it.videoId == item.videoId }
                        queue.appendRecommendations(track.items.drop(index + 1), request.owner)
                        next = track.next
                        exhausted = next == null
                    }
                }
                trackKey = track.key
                val resolved = track.items.firstOrNull { it.videoId == item.videoId }
                val enriched = if (resolved != null) mergeTrackMetadata(item, resolved) else item
                if (enriched != item) {
                    queue.replaceCurrent(enriched)
                }
                _state.update {
                    it.copy(
                        item = enriched,
                        loading = false,
                        alternatives = track.alternatives,
                    )
                }
                if (autoLoadExtras || lyricsRequested) retryLyrics()
                if (autoLoadExtras || relatedRequested) retryRelated()
            } catch (error: Exception) {
                if (error is CancellationException) currentCoroutineContext().ensureActive()
                if (isCurrent(request)) {
                    _state.update { it.copy(loading = false, lyricsLoading = false, relatedLoading = false, failed = true) }
                }
            }
        }
    }

    fun retry() {
        if (!state.value.loading) state.value.item?.let { open(it, forceReload = true) }
    }

    fun ensureLyrics() {
        lyricsRequested = true
        val current = state.value
        if (trackKey != null && current.lyrics == null && !current.lyricsFailed && lyricsRead?.isActive != true) {
            retryLyrics()
        }
    }

    fun ensureRelated() {
        relatedRequested = true
        val current = state.value
        if (trackKey != null && current.related == null && !current.relatedFailed && relatedRead?.isActive != true) {
            retryRelated()
        }
    }

    fun retryLyrics() {
        val key = trackKey ?: return
        if (lyricsRead?.isActive == true) return
        val request = currentRead()
        _state.update { it.copy(lyricsLoading = true, lyricsFailed = false) }
        lyricsRead = scope.launch {
            try {
                val lyrics = repository.lyrics(key)
                if (isCurrent(request)) _state.update { it.copy(lyrics = lyrics, lyricsLoading = false) }
            } catch (error: Exception) {
                if (error is CancellationException) currentCoroutineContext().ensureActive()
                if (isCurrent(request)) {
                    _state.update { it.copy(lyricsLoading = false, lyricsFailed = !unavailable(error)) }
                }
            }
        }
    }

    fun retryRelated() {
        val key = trackKey ?: return
        if (relatedRead?.isActive == true || relatedAppend?.isActive == true) return
        val request = currentRead()
        _state.update { it.copy(relatedLoading = true, relatedFailed = false) }
        relatedRead = scope.launch {
            try {
                val related = repository.related(key)
                if (isCurrent(request)) _state.update { it.copy(related = related, relatedLoading = false) }
            } catch (error: Exception) {
                if (error is CancellationException) currentCoroutineContext().ensureActive()
                if (isCurrent(request)) {
                    _state.update { it.copy(relatedLoading = false, relatedFailed = !unavailable(error)) }
                }
            }
        }
    }

    fun moreRelated() {
        if (relatedAppend?.isActive == true || state.value.relatedLoading) return
        val page = state.value.related ?: return
        val sectionIndex = if (page.next == null) page.sections.indexOfFirst { it.next != null }.takeIf { it >= 0 } else null
        val cursor = page.next ?: sectionIndex?.let { page.sections[it].next } ?: return
        val request = currentRead()
        _state.update { it.copy(relatedAppending = true, relatedAppendFailed = false) }
        relatedAppend = scope.launch {
            try {
                val result = repository.next(cursor)
                if (!isCurrent(request)) return@launch
                _state.update { it.copy(related = page.append(sectionIndex, result), relatedAppending = false) }
            } catch (error: Exception) {
                if (error is CancellationException) currentCoroutineContext().ensureActive()
                if (isCurrent(request)) _state.update { it.copy(relatedAppending = false, relatedAppendFailed = true) }
            }
        }
    }

    fun allowsRecommendations() = radio || autoplay()

    fun canExtend() = program && !exhausted && state.value.item?.music != null && allowsRecommendations()

    fun extend(onReady: () -> Unit) {
        if (!canExtend() || extension?.isActive == true) return
        val item = state.value.item ?: return
        val cursor = next
        val request = currentRead()
        val queueRequest = queueEpoch
        _state.update { it.copy(extending = true, extensionFailed = false) }
        extension = scope.launch {
            try {
                val track = if (cursor != null) repository.nextQueue(cursor) else repository.radio(item.videoId)
                if (!isCurrent(request) || queueRequest != queueEpoch) return@launch
                if (!allowsRecommendations()) {
                    _state.update { it.copy(extending = false) }
                    return@launch
                }
                val index = if (cursor == null) track.items.indexOfFirst { it.videoId == item.videoId } else -1
                queue.appendRecommendations(track.items.drop(index + 1), request.owner)
                next = track.next?.takeUnless { it == cursor }
                exhausted = next == null
                _state.update { it.copy(extending = false) }
                onReady()
            } catch (error: Exception) {
                if (error is CancellationException) currentCoroutineContext().ensureActive()
                if (isCurrent(request) && queueRequest == queueEpoch) {
                    _state.update { it.copy(extending = false, extensionFailed = true) }
                }
            }
        }
    }

    fun cancelQueueRequests() {
        queueEpoch++
        extension?.cancel()
        next = null
        program = false
        queueRetired = true
        radio = false
        seed = false
        exhausted = false
        _state.update { it.copy(extending = false, extensionFailed = false) }
    }

    fun reset() {
        retireTrackReads()
        cancelQueueRequests()
        queueRetired = false
        _state.value = MusicPlaybackState()
    }

    private fun retireTrackReads() {
        epoch++
        details?.cancel()
        lyricsRead?.cancel()
        lyricsRead = null
        relatedRead?.cancel()
        relatedRead = null
        relatedAppend?.cancel()
        relatedAppend = null
        trackKey = null
        lyricsRequested = false
        relatedRequested = false
    }

    private fun currentRead() = TrackRead(epoch, generation(), queue.currentOwner())

    private fun isCurrent(read: TrackRead) =
        read.epoch == epoch && read.generation == generation() && read.owner == queue.currentOwner()

    private fun unavailable(error: Exception) = (error as? RequestException)?.failure?.kind == RequestFailure.UNSUPPORTED

    private fun mergeTrackMetadata(target: QueueItem, source: QueueItem): QueueItem {
        val mergedAuthor = target.author?.takeIf { it.isNotBlank() }
            ?: source.author?.takeIf { it.isNotBlank() }
            ?: source.music?.artists?.joinToString(", ") { it.title }?.takeIf { it.isNotBlank() }
        val mergedThumb = target.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: source.thumbnailUrl?.takeIf { it.isNotBlank() }
        val baseMusic = target.music
        val srcMusic = source.music
        val mergedMusic = if (baseMusic != null && srcMusic != null) {
            baseMusic.copy(
                artists = baseMusic.artists.ifEmpty { srcMusic.artists },
                album = baseMusic.album ?: srcMusic.album,
                subtitle = baseMusic.subtitle.ifBlank { srcMusic.subtitle },
            )
        } else {
            baseMusic ?: srcMusic
        }
        return target.copy(
            title = target.title.ifBlank { source.title },
            author = mergedAuthor,
            thumbnailUrl = mergedThumb,
            music = mergedMusic,
        )
    }
}
