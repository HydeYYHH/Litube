package com.hhst.youtubelite.search

import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.search.data.UnifiedSearchRepository
import com.hhst.youtubelite.search.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class UnifiedSearchRepositoryTest {
    @Test fun oneSourceCanFailAndRetryWithoutDiscardingOrReloadingTheOther() = runTest {
        var videoReads = 0
        var musicReads = 0
        val videos = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters): SearchPage {
                videoReads++
                return SearchPage(query, listOf(SearchResult("video", "Video", "", "", "", "", "", "")))
            }
        }
        val music = MusicSearch {
            if (++musicReads == 1) error("offline")
            MusicPage(sections = listOf(MusicSection("Songs", listOf(MusicEntry(MusicKind.SONG, "Song", "song")))))
        }
        val repository = UnifiedSearchRepository(videos, music) { 1L }
        val first = repository.search("query")
        assertEquals("video", first.results.single().id)
        val retry = first.sources.single { it.id == "music" }.retry!!
        val recovered = repository.next("query", SearchFilters(), retry)
        assertEquals(1, videoReads)
        assertEquals(2, musicReads)
        assertEquals("video", recovered.results.single().id)
        assertEquals("song", recovered.music.single().videoId)
        assertTrue(recovered.sources.none { it.failed })
    }

    @Test fun identicalMediaIsShownOnceAndRetiredCursorsCannotReadAnotherAccount() = runTest {
        var generation = 1L
        val videos = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters) = SearchPage(query,
                listOf(SearchResult("same", "Video", "", "", "", "", "", "")), nextCursor = "next")
        }
        val repository = UnifiedSearchRepository(videos, MusicSearch { MusicPage(sections = listOf(
            MusicSection("Songs", listOf(MusicEntry(MusicKind.SONG, "Song", "same"))))) }) { generation }
        val first = repository.search("query")
        assertTrue(first.results.isEmpty())
        assertEquals(1, first.music.size)
        generation++
        try { repository.next("query", SearchFilters(), first.nextCursor!!); fail("Retired account cursor accepted") }
        catch (_: CancellationException) { }
    }

    @Test fun ordinaryVideoRendersWhileMusicIsPendingAndUnavailableDuplicateCannotReplaceIt() = runTest {
        val musicReady = CompletableDeferred<MusicPage>()
        val gotVideo = CompletableDeferred<SearchPage>()
        val videos = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters) =
                SearchPage(query, listOf(SearchResult("same", "Video", "", "", "", "", "", "")))
        }
        val repository = UnifiedSearchRepository(videos, MusicSearch { musicReady.await() }) { 1L }
        val pages = mutableListOf<SearchPage>()
        val collection = launch {
            repository.searchUpdates("query", SearchFilters()).collect { page ->
                pages += page
                gotVideo.complete(page)
            }
        }
        val partial = gotVideo.await()
        assertEquals("same", partial.results.single().id)
        assertTrue(partial.sources.single { it.id == "music" }.loading)
        musicReady.complete(MusicPage(sections = listOf(MusicSection("Songs", listOf(
            MusicEntry(MusicKind.SONG, "Unavailable", "same", available = false))))))
        collection.join()
        assertEquals("same", pages.last().results.single().id)
        assertTrue(pages.last().music.isEmpty())
    }

    @Test fun continuationFailureRetriesSameCursorAndKeepsLoadedRows() = runTest {
        val reads = mutableListOf<String>()
        fun result(id: String) = SearchResult(id, id, "", "", "", "", "", "")
        val videos = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters): SearchPage {
                reads += "initial"
                return SearchPage(query, listOf(result("a")), nextCursor = "second")
            }
            override suspend fun next(query: String, filters: SearchFilters, cursor: String): SearchPage {
                reads += cursor
                if (cursor == "third" && reads.count { it == cursor } == 1) error("Offline")
                return if (cursor == "second") SearchPage(query, listOf(result("b")), nextCursor = "third")
                    else SearchPage(query, listOf(result("c")))
            }
        }
        val filters = SearchFilters(type = SearchResultType.Videos)
        val repository = UnifiedSearchRepository(videos, MusicSearch { error("unexpected") }) { 1L }
        val first = repository.search("query", filters)
        val second = repository.next("query", filters, first.nextCursor!!)
        val failed = repository.next("query", filters, second.nextCursor!!)
        assertEquals(listOf("a", "b"), failed.results.map { it.id })
        val recovered = repository.next("query", filters, failed.sources.single().retry!!)
        assertEquals(listOf("a", "b", "c"), recovered.results.map { it.id })
        assertEquals(listOf("initial", "second", "third", "third"), reads)
    }

    @Test fun nativeVideoFilterDoesNotQueryMusic() = runTest {
        val filters = SearchFilters(SearchResultType.Videos, selection = SearchSelection(type = SearchItemKind.VIDEO))
        val videos = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters): SearchPage = error("unused")
            override suspend fun selectFilter(query: String, optionId: String) =
                SearchPage(query, emptyList(), appliedFilters = filters.copy(type = SearchResultType.All))
        }
        var musicReads = 0
        val repository = UnifiedSearchRepository(videos, MusicSearch { musicReads++; MusicPage() }) { 1L }
        val page = repository.selectFilter("query", "video", filters)
        assertEquals(SearchResultType.Videos, page.appliedFilters?.type)
        assertEquals(listOf("youtube"), page.sources.map { it.id })
        assertEquals(0, musicReads)
    }

    @Test fun shortsAreDeduplicatedAgainstVideosAndMusicAndUnrelatedMusicIsFilteredOnAllTab() = runTest {
        val videos = object : SearchRepository {
            override suspend fun search(query: String, filters: SearchFilters) = SearchPage(
                query = query,
                results = listOf(SearchResult("vid-1", "Kotlin Flows Tutorial", "Dev", "c1", "", "", "", "")),
                shorts = listOf(
                    SearchResult("vid-1", "Dup Video", "Dev", "c1", "", "", "", ""),
                    SearchResult("song-1", "Dup Song", "Artist", "c2", "", "", "", ""),
                    SearchResult("short-unique", "Kotlin Flows Short", "Dev", "c1", "", "", "", ""),
                ),
            )
        }
        val music = MusicSearch {
            MusicPage(sections = listOf(MusicSection("Songs", listOf(
                MusicEntry(MusicKind.SONG, "Kotlin Flows Lo-Fi", "song-1"),
                MusicEntry(MusicKind.SONG, "Unrelated Pop Track", "unrelated-1"),
                MusicEntry(MusicKind.SONG, "Another Unrelated Track", "unrelated-2"),
            ))))
        }
        val repository = UnifiedSearchRepository(videos, music) { 1L }
        val page = repository.search("kotlin flows", SearchFilters(SearchResultType.All))
        assertEquals(listOf("song-1"), page.music.map { it.videoId })
        assertEquals(listOf("short-unique"), page.shorts.map { it.id })
    }

    private class MusicSearch(val search: suspend () -> MusicPage) : MusicRepository {
        override suspend fun search(query: String, kind: MusicKind?) = search()
        override suspend fun page(request: MusicRequest) = error("unused")
        override suspend fun next(cursor: String) = error("unused")
        override suspend fun filter(key: String) = error("unused")
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun track(videoId: String, playlistId: String?) = error("unused")
        override suspend fun radio(videoId: String) = error("unused")
        override suspend fun nextQueue(cursor: String) = error("unused")
        override suspend fun lyrics(track: String) = error("unused")
        override suspend fun related(track: String) = error("unused")
        override suspend fun perform(key: String) = Unit
    }
}
