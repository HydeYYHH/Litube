package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.music.domain.MusicRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.MusicLibrarySection
import java.util.Collections
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import com.hhst.youtubelite.post.data.FixturePostRepository

class MediaMusicReadWriteMatrixTest {
    private class Fixture {
        val requests = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val context = catalogAccountContext()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            val path = request.url.encodedPath
            requests += path to body
            assertEquals("https://music.youtube.com", request.header("Origin"))
            assertTrue(body.contains("WEB_REMIX"))
            val reply = when {
                path.endsWith("/feedback") -> """{"feedbackResponses":[{"isProcessed":true}]}"""
                path.endsWith("/music/get_search_suggestions") -> """{"contents":[{"searchSuggestionsSectionListRenderer":{"contents":[
                    {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"song suggestion"}]}}}]}}]}"""
                path.endsWith("/next") -> musicProtocolQueue(body.contains("radio-next"))
                body.contains("lyrics-id") -> """{"contents":{"sectionListRenderer":{"contents":[{"musicDescriptionShelfRenderer":{
                    "description":{"runs":[{"text":"Line one\nLine two"}]},"footer":{"runs":[{"text":"Provider"}]}}}]}}}"""
                body.contains("page-next") -> """{"continuationContents":{"musicShelfContinuation":{"contents":[${musicProtocolItem("lmnopqrstuv", "Second")}]}}}"""
                else -> musicProtocolPage()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(reply.toResponseBody()).build()
        }.build()) { context }
        val repository = MediaMusicRepository(client, CatalogTestSession { context })
    }

    @Test fun homeFilterContinuationAndEverySearchKindUseIssuedMusicRoutes() = runBlocking {
        val fixture = Fixture()
        val first = fixture.repository.page(MusicRequest())
        assertEquals("abcdefghijk", first.entries.single().videoId)
        val filter = first.filters.single()
        assertEquals("Songs", filter.title)
        assertEquals("abcdefghijk", fixture.repository.filter(filter.key).entries.single().videoId)
        assertTrue(fixture.requests.last().second.contains("filter-songs"))
        val next = fixture.repository.next(requireNotNull(first.next))
        assertEquals("lmnopqrstuv", next.entries.single().videoId)
        assertNull(next.next)
        for (kind in listOf(null, MusicKind.SONG, MusicKind.VIDEO, MusicKind.ALBUM,
            MusicKind.ARTIST, MusicKind.PLAYLIST, MusicKind.PODCAST, MusicKind.EPISODE)) {
            assertEquals("abcdefghijk", fixture.repository.search("song", kind).entries.single().videoId)
            assertTrue(fixture.requests.last().first.endsWith("/search"))
        }
    }

    @Test fun everyLibrarySectionAndSuggestionsKeepTheSharedAccount() = runBlocking {
        val fixture = Fixture()
        for (section in MusicLibrarySection.entries) {
            val page = fixture.repository.page(MusicRequest(library = section.name))
            assertEquals("abcdefghijk", page.entries.single().videoId)
        }
        assertEquals(listOf("song suggestion"), fixture.repository.suggestions("song"))
        assertEquals(MusicLibrarySection.entries.size + 1, fixture.requests.size)
    }

    @Test fun trackRadioQueueLyricsRelatedAndMutationRetainTheirCapabilities() = runBlocking {
        val fixture = Fixture()
        val track = fixture.repository.track("abcdefghijk", null)
        assertEquals("abcdefghijk", track.items.single().videoId)
        val lyrics = fixture.repository.lyrics(track.key)
        assertEquals("Line one\nLine two", lyrics.text)
        assertEquals("Provider", lyrics.source)
        assertEquals("abcdefghijk", fixture.repository.related(track.key).entries.single().videoId)
        val radio = fixture.repository.radio("abcdefghijk")
        assertEquals("abcdefghijk", fixture.repository.nextQueue(requireNotNull(radio.next)).items.single().videoId)
        val page = fixture.repository.page(MusicRequest())
        fixture.repository.perform(page.commands.single().key)
        assertEquals(1, fixture.requests.count { it.first.endsWith("/feedback") })
        assertTrue(fixture.requests.last().second.contains("save-track"))
    }

    @Test fun channelMusicSearchKeepsOnlyTheRequestedArtistAndSkipsBlankQueries() = runBlocking {
        val fixture = Fixture()
        val repository = MediaChannelRepository(fixture.client, FixturePostRepository(),
            session = CatalogTestSession { fixture.context })
        assertEquals(listOf("abcdefghijk"), repository.searchMusic("UCartist", "song", null).map { it.videoId })
        assertTrue(repository.searchMusic("UCartist", " ", null).isEmpty())
        assertEquals(1, fixture.requests.size)
    }
}
