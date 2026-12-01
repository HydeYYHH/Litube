package com.hhst.youtubelite.search.data

import com.hhst.youtubelite.core.VerificationRequired
import com.hhst.youtubelite.core.trafficChallenge
import com.hhst.youtubelite.data.media.MediaException
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.music.domain.MusicPage
import com.hhst.youtubelite.music.domain.MusicRepository
import com.hhst.youtubelite.search.domain.SearchFilters
import com.hhst.youtubelite.search.domain.SearchItemKind
import com.hhst.youtubelite.search.domain.SearchPage
import com.hhst.youtubelite.search.domain.SearchRelevance
import com.hhst.youtubelite.search.domain.SearchRepository
import com.hhst.youtubelite.search.domain.SearchResultType
import com.hhst.youtubelite.search.domain.SearchSource
import java.util.UUID
import com.hhst.youtubelite.search.domain.SearchUploadDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch

class UnifiedSearchRepository(
    private val videos: SearchRepository,
    private val music: MusicRepository,
    private val generation: () -> Long,
) : SearchRepository by videos {
    private enum class Source(val id: String) { YouTube("youtube"), Music("music") }
    private data class Results(
        val query: String,
        val filters: SearchFilters,
        val generation: Long,
        val trace: String = UUID.randomUUID().toString(),
        val videos: SearchPage? = null,
        val music: MusicPage? = null,
        val failures: Map<Source, Exception> = emptyMap(),
        val pending: Set<Source> = emptySet(),
    )
    private data class Cursor(val results: Results, val source: Source? = null)
    private data class MusicContinuation(val shelf: Int?, val key: String)
    private val cursors = LinkedHashMap<String, Cursor>()

    override suspend fun search(query: String, filters: SearchFilters): SearchPage = searchUpdates(query, filters).last()

    override fun searchUpdates(query: String, filters: SearchFilters) = flow {
        coroutineScope {
            val canonical = filters.unified()
            var results = Results(query, canonical, generation(), pending = sources(canonical))
            val initial = results
            val updates = Channel<(Results) -> Results>(initial.pending.size)
            if (Source.YouTube in initial.pending) launch {
                val read = attempt(initial, Source.YouTube, "initial") { videos.search(query, canonical) }
                updates.send { value ->
                    value.copy(videos = read.getOrNull()).finished(Source.YouTube, read.exceptionOrNull())
                }
            }
            if (Source.Music in initial.pending) launch {
                val read = attempt(initial, Source.Music, "initial") { music.search(query, canonical.type.musicKind) }
                updates.send { value ->
                    value.copy(music = read.getOrNull()).finished(Source.Music, read.exceptionOrNull())
                }
            }
            repeat(initial.pending.size) {
                results = updates.receive()(results)
                current(results.generation)
                // Keep the skeleton while no source has returned a page. If every source
                // fails, the final update provides independent recovery actions.
                if (results.pending.isEmpty() || results.videos != null || results.music != null) {
                    emit(page(results))
                }
            }
        }
    }

    override suspend fun selectFilter(query: String, optionId: String): SearchPage {
        val owner = generation()
        val video = videos.selectFilter(query, optionId)
        current(owner)
        val filters = (video.appliedFilters ?: SearchFilters()).unified()
        return withMusicForFilter(Results(query, filters, owner, videos = video))
    }

    override suspend fun selectFilter(query: String, optionId: String, expected: SearchFilters): SearchPage = coroutineScope {
        val canonicalExpected = expected.unified()
        val initial = Results(query, canonicalExpected, generation())
        val expectedMusic = if (Source.Music in sources(canonicalExpected)) async {
            attempt(initial, Source.Music, "filter") { music.search(query, canonicalExpected.type.musicKind) }
        } else null
        val video = attempt(initial, Source.YouTube, "filter") { videos.selectFilter(query, optionId) }
        current(initial.generation)
        val applied = video.getOrNull()?.appliedFilters?.unified() ?: initial.filters
        val updated = initial.copy(filters = applied, videos = video.getOrNull())
            .finished(Source.YouTube, video.exceptionOrNull())
        if (Source.Music !in sources(applied)) {
            expectedMusic?.cancel()
            return@coroutineScope page(updated)
        }
        if (expectedMusic != null && applied.type.musicKind == canonicalExpected.type.musicKind) {
            val read = expectedMusic.await()
            current(updated.generation)
            return@coroutineScope page(updated.copy(music = read.getOrNull()).finished(Source.Music, read.exceptionOrNull()))
        }
        expectedMusic?.cancel()
        withMusicForFilter(updated)
    }

    private suspend fun withMusicForFilter(results: Results): SearchPage {
        if (Source.Music !in sources(results.filters)) return page(results)
        val read = attempt(results, Source.Music, "filter") {
            music.search(results.query, results.filters.type.musicKind)
        }
        current(results.generation)
        return page(results.copy(music = read.getOrNull()).finished(Source.Music, read.exceptionOrNull()))
    }

    override suspend fun next(query: String, filters: SearchFilters, cursor: String): SearchPage = coroutineScope {
        val issued = synchronized(cursors) { cursors[cursor] } ?: throw CancellationException("Search expired")
        val old = issued.results
        require(old.query == query && old.filters == filters.unified())
        current(old.generation)
        val video = if (old.canRead(Source.YouTube, issued.source, old.videos?.nextCursor)) async {
            val next = old.videos?.nextCursor
            attempt(old, Source.YouTube, if (next == null) "initial" else "continuation") {
                if (next == null) videos.search(query, old.filters)
                else mergeVideos(requireNotNull(old.videos), videos.next(query, old.filters, next))
            }
        } else null
        val target = old.music?.continuation()
        val songs = if (old.canRead(Source.Music, issued.source, target?.key)) async {
            attempt(old, Source.Music, if (target == null) "initial" else "continuation") {
                if (target == null) music.search(query, old.filters.type.musicKind)
                else requireNotNull(old.music).append(target.shelf, music.next(target.key))
            }
        } else null
        val videoRead = video?.await()
        val musicRead = songs?.await()
        current(old.generation)
        var updated = old
        if (videoRead != null) updated = updated.copy(videos = videoRead.getOrNull() ?: old.videos)
            .finished(Source.YouTube, videoRead.exceptionOrNull())
        if (musicRead != null) updated = updated.copy(music = musicRead.getOrNull() ?: old.music)
            .finished(Source.Music, musicRead.exceptionOrNull())
        page(updated)
    }

    private fun Results.canRead(source: Source, retry: Source?, next: String?): Boolean =
        if (retry != null) retry == source && source in failures else source !in failures && next != null

    private fun Results.finished(source: Source, error: Throwable?): Results = copy(
        pending = pending - source,
        failures = if (error is Exception) failures + (source to error) else failures - source,
    )

    private fun MusicPage.continuation(): MusicContinuation? =
        next?.let { MusicContinuation(null, it) } ?: sections.withIndex().firstNotNullOfOrNull { (index, section) ->
            section.next?.let { MusicContinuation(index, it) }
        }

    private fun page(value: Results): SearchPage {
        val video = value.videos ?: SearchPage(value.query, emptyList())
        val music = value.music?.entries.orEmpty().groupBy { it.key }.values.map { entries ->
            entries.firstOrNull { it.available } ?: entries.first()
        }
        val musicIds = music.filter { it.available }.mapNotNull { it.videoId }.toSet()
        val videoIds = video.results.map { it.id }.toSet()
        val playlistIds = video.playlists.map { it.id }.toSet()
        val channelIds = video.channels.map { it.id }.toSet()
        val settled = value.pending.isEmpty()
        val hasNext = Source.YouTube !in value.failures && video.nextCursor != null ||
            Source.Music !in value.failures && value.music?.continuation() != null
        val filteredVideos = video.results.filterNot { it.id in musicIds }
        val filteredMusic = music.filterNot {
            !it.available && it.videoId in videoIds ||
                it.playlistId in playlistIds && it.videoId == null || it.browseId in channelIds
        }
        val rankedMusic = if (value.filters.type == SearchResultType.All) {
            SearchRelevance.filterRelevantMusicForAll(
                value.query,
                filteredMusic,
                filteredVideos.isNotEmpty() || video.channels.isNotEmpty() || video.playlists.isNotEmpty(),
            )
        } else {
            filteredMusic
        }
        val rankedMusicIds = rankedMusic.filter { it.available }.mapNotNull { it.videoId }.toSet()
        return video.copy(
            results = video.results.filterNot { it.id in rankedMusicIds },
            music = rankedMusic,
            shorts = video.shorts.filterNot { it.id in videoIds || it.id in rankedMusicIds },
            nextCursor = if (settled && hasNext) issue(Cursor(value)) else null,
            appliedFilters = value.filters,
            accumulated = true,
            sources = sources(value.filters).map { source ->
                val failure = value.failures[source]
                SearchSource(source.id, failure != null,
                    if (settled && failure != null) issue(Cursor(value, source)) else null,
                    loading = source in value.pending, verification = verification(failure))
            },
        )
    }

    private fun verification(error: Exception?): VerificationRequired? = (error as? MediaException)?.let(::trafficChallenge)

    private fun issue(cursor: Cursor): String = synchronized(cursors) {
        UUID.randomUUID().toString().also { key ->
            cursors[key] = cursor
            while (cursors.size > 64) cursors.remove(cursors.keys.first())
        }
    }

    private fun current(owner: Long) {
        if (generation() != owner) throw CancellationException("Session changed")
    }

    private suspend fun <T> attempt(
        results: Results,
        source: Source,
        phase: String,
        fetch: suspend () -> T,
    ): Result<T> = try {
        Result.success(fetch())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val failure = (error as? MediaException)?.failure
        AppLog.event(AppLog.Category.NETWORK, "search_source_error", mapOf(
            "trace" to results.trace, "source" to source.id, "phase" to phase,
            "kind" to (failure?.kind?.name ?: error.javaClass.simpleName),
            "code" to failure?.code, "http_status" to failure?.status,
        ))
        Result.failure(error)
    }

    private fun mergeVideos(old: SearchPage, next: SearchPage) = old.copy(
        results = (old.results + next.results).distinctBy { it.id },
        playlists = (old.playlists + next.playlists).distinctBy { it.id },
        channels = (old.channels + next.channels).distinctBy { it.id },
        shorts = (old.shorts + next.shorts).distinctBy { it.id },
        nextCursor = next.nextCursor?.takeUnless { it == old.nextCursor },
    )

    private fun sources(filters: SearchFilters): Set<Source> = buildSet {
        if (filters.type in videoTypes) add(Source.YouTube)
        if (filters.type in musicTypes && (filters.type.musicKind != null ||
                filters.uploaded == SearchUploadDate.Anytime &&
                filters.selection == null)) add(Source.Music)
    }

    private fun SearchFilters.unified(): SearchFilters = when (selection?.type) {
        SearchItemKind.VIDEO, SearchItemKind.MOVIE -> copy(type = SearchResultType.Videos)
        else -> this
    }

    companion object {
        private val videoTypes = setOf(SearchResultType.All, SearchResultType.Videos, SearchResultType.Channels,
            SearchResultType.Playlists, SearchResultType.Shorts)
        private val musicTypes = setOf(SearchResultType.All, SearchResultType.Songs, SearchResultType.Albums,
            SearchResultType.Artists, SearchResultType.Playlists, SearchResultType.Podcasts, SearchResultType.Episodes)
    }
}

val SearchResultType.musicKind: MusicKind? get() = when (this) {
    SearchResultType.Songs -> MusicKind.SONG
    SearchResultType.Albums -> MusicKind.ALBUM
    SearchResultType.Artists -> MusicKind.ARTIST
    SearchResultType.Podcasts -> MusicKind.PODCAST
    SearchResultType.Episodes -> MusicKind.EPISODE
    SearchResultType.Playlists -> MusicKind.PLAYLIST
    else -> null
}
