package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.home.domain.FeedItem
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class HomeVisitorBootstrapTest {
    @Before fun setup() { MediaSession.initialize(MemoryAuthStore()) }
    @After fun cleanup() { MediaSession.initialize(MemoryAuthStore()) }

    private val requests = Collections.synchronizedList(mutableListOf<Request>())
    private val documents = AtomicInteger()
    private val browses = AtomicInteger()
    private val document = """<script>ytcfg.set({"LOGGED_IN":false,"VISITOR_DATA":"paired-visitor"});</script>"""
    private val home = """{"contents":{"richGridRenderer":{"contents":[
        {"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Server recommendation"},
          "onLongPressCommand":{"showEngagementPanelEndpoint":{"identifier":{"tag":"PAcontext_menu"},
          "globalConfiguration":{"params":"public-channel-lookup"}}}}}
    ]}}}"""

    private fun repository(beforeDocument: (Int) -> Unit): MediaHomeRepository {
        val transport = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val content = when {
                request.method == "GET" && request.url.encodedPath == "/" -> {
                    beforeDocument(documents.incrementAndGet())
                    document
                }
                request.method == "POST" && request.url.encodedPath == "/youtubei/v1/browse" -> {
                    browses.incrementAndGet()
                    assertTrue(MediaSession.anonymousHomeIdentityVerified(MediaSession.snapshot()))
                    assertTrue(request.header("Cookie").orEmpty().contains("VISITOR_INFO1_LIVE=paired-cookie"))
                    val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    assertTrue(body.contains("paired-visitor"))
                    assertTrue(body.contains("FEwhat_to_watch"))
                    home
                }
                else -> error("Unexpected endpoint")
            }
            assertNull(request.header("Authorization"))
            assertNull(request.header("X-Goog-PageId"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .apply { if (request.method == "GET") addHeader("Set-Cookie", "VISITOR_INFO1_LIVE=paired-cookie; Path=/") }
                .body(content.toResponseBody()).build()
        }.build()
        return MediaHomeRepository(MediaClient(transport, MediaSession::freshContext))
    }

    @Test fun transientTlsFailureRetriesTheDocumentThenInstallsItsIdentityBeforeNativeHome() = runBlocking {
        val before = MediaSession.snapshot().generation
        val repository = repository { attempt -> if (attempt == 1) throw SSLHandshakeException("fixture") }
        val page = repository.loadHome("All")
        assertEquals(listOf("abcdefghijk"), page.items.filterIsInstance<FeedItem.Video>().map { it.id })
        assertNull(page.catalog)
        assertEquals(listOf("GET", "GET", "POST"), requests.map { it.method })
        assertEquals(2, documents.get())
        assertEquals(1, browses.get())
        assertTrue(MediaSession.snapshot().generation > before)
        assertTrue(MediaSession.anonymousHomeIdentityVerified(MediaSession.snapshot()))
        repository.loadHome("All")
        assertEquals(2, documents.get())
        assertEquals(2, browses.get())
    }

    @Test fun persistentTlsFailureStopsAfterTwoDocumentsWithoutInstallingOrBrowsing() = runBlocking {
        val before = MediaSession.snapshot().generation
        val failure = runCatching { repository { throw SSLHandshakeException("fixture") }.loadHome("All") }
            .exceptionOrNull() as MediaException
        assertEquals(RequestFailure.TRANSPORT, failure.failure.kind)
        assertEquals("transport_tls", failure.failure.code)
        assertEquals(2, documents.get())
        assertEquals(0, browses.get())
        assertEquals(before, MediaSession.snapshot().generation)
        assertFalse(MediaSession.anonymousHomeIdentityVerified(MediaSession.snapshot()))
    }

    @Test fun anonymousCardsKeepChannelLookupWithoutGainingAccountActions() = runBlocking {
        val repository = repository { }
        val card = repository.loadHome("All").items.filterIsInstance<FeedItem.Video>().single()
        assertTrue(card.channelId.isBlank())
        assertNull(card.avatar)
        assertEquals("PAcontext_menu", card.menuEndpoint?.panelId)
        assertEquals("public-channel-lookup", card.menuEndpoint?.params)
        assertNull(card.feedbackGeneration)
        assertNull(card.notInterestedToken)
        assertNull(card.dontRecommendToken)
        val before = requests.size
        assertTrue(runCatching { repository.menu(card) }.exceptionOrNull() is CancellationException)
        assertEquals(before, requests.size)
    }

    @Test fun generationChangeAfterTlsFailurePreventsTheRetryAndVisitorInstallation() = runBlocking {
        val failure = runCatching {
            repository {
                MediaSession.initialize(MemoryAuthStore())
                throw SSLHandshakeException("fixture")
            }.loadHome("All")
        }.exceptionOrNull() as MediaException
        assertEquals(RequestFailure.AUTH, failure.failure.kind)
        assertEquals("session_changed", failure.failure.code)
        assertEquals(1, documents.get())
        assertEquals(0, browses.get())
        assertFalse(MediaSession.anonymousHomeIdentityVerified(MediaSession.snapshot()))
    }

    @Test fun cancelledBootstrapDoesNotRetryOrInstallAVisitor() = runBlocking {
        val failedDocument = CompletableDeferred<Unit>()
        val before = MediaSession.snapshot().generation
        val repository = repository {
            failedDocument.complete(Unit)
            throw SSLHandshakeException("fixture")
        }
        val request = launch { repository.loadHome("All") }
        try {
            withTimeout(5_000) { failedDocument.await() }
            request.cancelAndJoin()
            assertTrue(request.isCancelled)
            assertEquals(1, documents.get())
            assertEquals(0, browses.get())
            assertEquals(before, MediaSession.snapshot().generation)
            assertFalse(MediaSession.anonymousHomeIdentityVerified(MediaSession.snapshot()))
        } finally {
            request.cancelAndJoin()
        }
    }
}
