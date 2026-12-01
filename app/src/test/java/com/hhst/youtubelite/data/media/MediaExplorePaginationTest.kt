package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.explore.domain.ExploreCategory
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaExplorePaginationTest {
    private val context = RequestContext(visitor = "visitor", generation = 1)
    private fun repository(body: String, bodies: MutableList<String> = mutableListOf()) = MediaExploreRepository(MediaClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val requestBody = Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
            bodies += requestBody
            val response = if (requestBody.contains("\"continuation\"")) catalogContinuationFixture(body) else body
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(response.toResponseBody()).build()
        }.build(),
    ) { context }, session = CatalogTestSession { context })

    @Test fun aPlaylistShelfKeepsContentWithoutInventingANavigationRoute() = runBlocking {
        val body = """{"contents":[{"shelfRenderer":{"title":{"simpleText":"Charts"},
            "content":{"horizontalListRenderer":{"items":[{"playlistRenderer":{"playlistId":"chart"}}],
            "continuations":[{"nextContinuationData":{"continuation":"shelf-next"}}]}}}}]}"""
        val shelf = repository(body).explore(ExploreCategory.Music).sections.single()
        assertTrue(shelf.videos.isEmpty())
        assertEquals(listOf("chart"), shelf.playlists.map { it.id })
        assertNull(shelf.nextKey)
    }

    @Test fun anUnissuedShelfCursorDoesNotSendANetworkRequest() = runBlocking {
        val requests = mutableListOf<String>()
        val failure = runCatching { repository("{}", requests).exploreShelf(ExploreCategory.Sports, "shelf-current") }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(requests.isEmpty())
    }

    @Test fun aPageKeepsItsOwnedContinuationAndRejectsAnotherCategory() = runBlocking {
        val body = """{"contents":{"richGridRenderer":{"contents":[
            {"playlistRenderer":{"playlistId":"chart"}},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"page-next"}}}}
        ]}}}"""
        val requests = mutableListOf<String>()
        val repo = repository(body, requests)
        val first = repo.explore(ExploreCategory.Music)
        val cursor = requireNotNull(first.nextKey)
        assertNotEquals("page-next", cursor)
        assertTrue(runCatching { repo.exploreNext(ExploreCategory.Sports, cursor) }.exceptionOrNull() is CancellationException)
        assertEquals(1, requests.size)
        val next = repo.exploreNext(ExploreCategory.Music, cursor)
        assertEquals(listOf("chart"), next.playlists.map { it.id })
        assertTrue(requests.last().contains("page-next"))
        assertNotNull(next.nextKey)
    }
}
