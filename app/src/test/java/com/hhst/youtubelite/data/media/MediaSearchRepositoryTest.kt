package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.search.domain.SearchFilters
import com.hhst.youtubelite.search.domain.SearchResultType
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import kotlinx.coroutines.CancellationException
import org.junit.Test

class MediaSearchRepositoryTest {
    private class Recording(val bodies: Map<Int, Pair<Int, String>>, val calls: MutableList<String>) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
            synchronized(calls) { calls += body }
            val (code, payload) = bodies[calls.size - 1] ?: (502 to "")
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Rejected")
                .body((if (body.contains("\"continuation\"")) catalogContinuationFixture(payload) else catalogSearchFixture(payload)).toResponseBody("application/json".toMediaType()))
                .build()
        }
    }

    private fun client(bodies: Map<Int, Pair<Int, String>>): Pair<MediaClient, MutableList<String>> {
        val calls = mutableListOf<String>()
        return MediaClient(OkHttpClient.Builder().addInterceptor(Recording(bodies, calls)).build()) to calls
    }

    private fun panel() = """,{"searchFilterGroupRenderer":{"title":{"simpleText":"Type"},"contents":[
        {"searchFilterRenderer":{"label":{"simpleText":"Playlist"},"status":"FILTER_STATUS_OFF",
        "navigationEndpoint":{"searchEndpoint":{"params":"EgIQAw=="}}}}]}}"""

    @Test fun defaultSearchRetainsAResponseContainingOnlyOneNonVideoKind() = runBlocking {
        val renderers = listOf(
            """{"channelRenderer":{"channelId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","title":{"simpleText":"Channel"}}}""",
            """{"playlistRenderer":{"playlistId":"PLlessons","title":{"simpleText":"Playlist"}}}""",
            """{"reelItemRenderer":{"videoId":"aaaaaaaaaaa","headline":{"simpleText":"Short"}}}""",
        )
        for ((index, renderer) in renderers.withIndex()) {
            val (client, calls) = client(mapOf(0 to (200 to """{"contents":[$renderer]}""")))
            val page = MediaSearchRepository(client, session = CatalogTestSession()).search("query")
            assertTrue(page.results.isEmpty())
            assertEquals(if (index == 0) 1 else 0, page.channels.size)
            assertEquals(if (index == 1) 1 else 0, page.playlists.size)
            assertEquals(if (index == 2) 1 else 0, page.shorts.size)
            assertEquals(1, calls.size)
        }
    }

    @Test fun aFilteredSearchAppliesTheChipWithoutReReadingTheResponse() = runBlocking {
        val (client, calls) = client(mapOf(
            0 to (200 to """{"contents":[{"videoRenderer":{"videoId":"v1","title":{"simpleText":"Raw"}}}""" + panel() + "]}"),
            1 to (200 to """{"contents":[{"gridPlaylistRenderer":{"playlistId":"PL1","title":{"simpleText":"Open Movies"}}}]}"""),
        ))
        val page = MediaSearchRepository(client, session = CatalogTestSession()).search("open movie", SearchFilters(type = SearchResultType.Playlists))
        assertEquals(2, calls.size)
        assertTrue("chip params must ride the filtered request: ${calls[1]}", calls[1].contains("EgIQAw=="))
        assertEquals(listOf("PL1"), page.playlists.map { it.id })
    }

    @Test fun aMissingFilterPanelFailsTypedInsteadOfRequestingAgain() = runBlocking {
        val (client, calls) = client(mapOf(
            0 to (200 to """{"contents":[{"videoRenderer":{"videoId":"v1"}}]}"""),
        ))
        val failure = runCatching {
            MediaSearchRepository(client, session = CatalogTestSession()).search("open movie", SearchFilters(type = SearchResultType.Playlists))
        }.exceptionOrNull()
        assertTrue("expected a typed failure for a missing chip", failure is MediaException)
        assertEquals(1, calls.size)
    }

    @Test fun aFilteredContinuationKeepsItsIssuedRouteAndRejectsOtherQueriesOrFilters() = runBlocking {
        val (client, calls) = client(mapOf(
            0 to (200 to """{"contents":[{"videoRenderer":{"videoId":"v1"}}""" + panel() + "]}"),
            1 to (200 to """{"contents":{"richGridRenderer":{"contents":[
                {"playlistRenderer":{"playlistId":"PLfirst"}},
                {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"private-filter-next"}}}}
            ]}}}"""),
            2 to (200 to """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
                {"playlistRenderer":{"playlistId":"PLlast"}}
            ]}}]}"""),
        ))
        val repo = MediaSearchRepository(client, session = CatalogTestSession())
        val filters = SearchFilters(type = SearchResultType.Playlists)
        val first = repo.search("open movie", filters)
        val cursor = requireNotNull(first.nextCursor)
        assertNotEquals("private-filter-next", cursor)
        assertTrue(runCatching { repo.next("other movie", filters, cursor) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { repo.next("open movie", SearchFilters(), cursor) }.exceptionOrNull() is CancellationException)
        assertEquals(2, calls.size)
        val last = repo.next("open movie", filters, cursor)
        assertEquals(listOf("PLlast"), last.playlists.map { it.id })
        assertEquals(3, calls.size)
        assertTrue(calls.last().contains("private-filter-next"))
    }

    @Test fun aSuccessfulRefreshRetiresOldCursorsWhileAFailedRefreshKeepsThemUsable() = runBlocking {
        fun page(id: String, cursor: String? = null) = """{"contents":{"richGridRenderer":{"contents":[
            {"videoRenderer":{"videoId":"$id","title":{"simpleText":"Video"}}}
            ${cursor?.let { "," + """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$it"}}}}""" }.orEmpty()}
        ]}}}"""
        val (client, calls) = client(mapOf(
            0 to (200 to page("first", "old-next")),
            1 to (403 to "{}"),
            2 to (200 to page("old-tail")),
            3 to (200 to page("fresh", "fresh-next")),
            4 to (200 to page("fresh-tail")),
        ))
        val repo = MediaSearchRepository(client, session = CatalogTestSession())
        val old = requireNotNull(repo.search("q").nextCursor)
        assertTrue(runCatching { repo.search("q") }.exceptionOrNull() is MediaException)
        assertEquals("old-tail", repo.next("q", SearchFilters(), old).results.single().id)
        val fresh = requireNotNull(repo.search("q").nextCursor)
        assertTrue(runCatching { repo.next("q", SearchFilters(), old) }.exceptionOrNull() is CancellationException)
        assertEquals(4, calls.size)
        assertEquals("fresh-tail", repo.next("q", SearchFilters(), fresh).results.single().id)
        assertEquals(5, calls.size)
    }
}
