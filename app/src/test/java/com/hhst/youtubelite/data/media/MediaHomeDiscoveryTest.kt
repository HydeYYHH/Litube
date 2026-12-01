package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaHomeDiscoveryTest {
    private var context = RequestContext(visitor = "visitor", generation = 7)
    private val requests = Collections.synchronizedList(mutableListOf<Request>())
    private fun repository(body: String = """{"contents":{"richGridRenderer":{"contents":[]}}}""", status: Int = 200): MediaHomeRepository {
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            val continued = requestBody(chain.request()).contains("\"continuation\"")
            val response = if (continued) catalogContinuationFixture(body) else body
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body(response.toResponseBody()).build()
        }.build(), { context })
        return MediaHomeRepository(client, session = CatalogTestSession { context })
    }
    private fun video(next: String? = null) = """{"contents":{"richGridRenderer":{"contents":[
        {"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Recommended"}}}
        ${next?.let { "," + """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$it"}}}}""" }.orEmpty()}
    ]}}}"""
    private fun requestBody(request: Request) = Buffer().also { request.body?.writeTo(it) }.readUtf8()

    @Test fun emptyAnonymousHomeStaysEmptyWithoutReadingPublicDirectories() = runBlocking {
        val page = repository().loadHome("All")
        assertTrue(page.items.isEmpty())
        assertNull(page.catalog)
        assertNull(page.nextKey)
        assertEquals(1, requests.size)
        assertTrue(requestBody(requests.single()).contains("FEwhat_to_watch"))
        assertTrue(requests.none { it.header("Authorization") != null })
    }

    @Test fun realRecommendationsComeFromOneNativeHomeRead() = runBlocking {
        val page = repository(video()).loadHome("All")
        assertEquals(listOf("abcdefghijk"), page.items.map { it.id })
        assertNull(page.catalog)
        assertEquals(1, requests.size)
        assertTrue(requestBody(requests.single()).contains("\"clientName\":\"WEB\""))
    }

    @Test fun signedInEmptyHomeKeepsItsOwnState() = runBlocking {
        context = catalogAccountContext(7)
        assertTrue(repository().loadHome("All").items.isEmpty())
        assertEquals(1, requests.size)
        assertTrue(requests.single().header("Authorization")!!.startsWith("SAPISIDHASH "))
    }

    @Test fun failedHomeDoesNotSilentlyTurnIntoPublicContent() = runBlocking {
        assertTrue(runCatching { repository(status = 403).loadHome("All") }.exceptionOrNull() is MediaException)
        assertEquals(1, requests.size)
        assertFalse(requestBody(requests.single()).contains("FEtopics_"))
    }

    @Test fun nativeContinuationIsOpaqueAndCannotCrossFilterOrIdentity() = runBlocking {
        val repo = repository(video("private-home-next"))
        val page = repo.loadHome("All")
        val cursor = requireNotNull(page.nextKey)
        assertNotEquals("private-home-next", cursor)
        assertTrue(runCatching { repo.loadHome("Gaming", cursor) }.exceptionOrNull() is CancellationException)
        assertEquals(1, requests.size)
        repo.loadHome("All", cursor)
        assertTrue(requestBody(requests.last()).contains("private-home-next"))
        assertFalse(requestBody(requests.last()).contains("FEtopics_"))
        context = context.copy(generation = 8)
        assertTrue(runCatching { repo.loadHome("All", cursor) }.exceptionOrNull() is CancellationException)
        assertEquals(2, requests.size)
    }

    @Test fun publicDiscoveryTokensCannotReachTheHomeEndpoint() = runBlocking {
        assertTrue(runCatching { repository().loadHome("All", "discovery:any") }.exceptionOrNull() is CancellationException)
        assertTrue(requests.isEmpty())
    }

    @Test fun onlyASuccessfulRefreshRetiresThePreviousHomeContinuation() = runBlocking {
        var count = 0
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val index = count++
            val next = when (index) { 0 -> "old-next"; 3 -> "fresh-next"; else -> null }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (index == 1) 403 else 200).message("fixture")
                .body((if (index == 1) "{}" else if (requestBody(chain.request()).contains("\"continuation\"")) catalogContinuationFixture(video(next)) else video(next)).toResponseBody()).build()
        }.build(), { context })
        val repo = MediaHomeRepository(client, session = CatalogTestSession { context })
        val old = requireNotNull(repo.loadHome("All").nextKey)
        assertTrue(runCatching { repo.loadHome("All") }.exceptionOrNull() is MediaException)
        assertEquals(1, repo.loadHome("All", old).items.size)
        val fresh = requireNotNull(repo.loadHome("All").nextKey)
        assertTrue(runCatching { repo.loadHome("All", old) }.exceptionOrNull() is CancellationException)
        assertEquals(4, count)
        assertEquals(1, repo.loadHome("All", fresh).items.size)
        assertEquals(5, count)
    }
}
