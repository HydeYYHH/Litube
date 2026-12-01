package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerDetails
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerTracking
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import com.hhst.youtubelite.extractor.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SharedPlayerDetailsTest {
    private val videoId = "abcdefghijk"
    private val context = RequestContext(visitor = "visitor", language = "en", region = "US", generation = 7L)
    private fun details(title: String = "Extracted") = PlayerDetails(videoId, title, "Author", "UCowner",
        "Description", 200, 100, "https://i.ytimg.com/thumb.jpg", false,
        tracking = PlayerTracking("https://www.youtube.com/api/stats/playback?issuer=anonymous",
            "https://s.youtube.com/api/stats/watchtime?issuer=anonymous"))

    @Test fun watchReadReusesPublishedPlayerDetailsWithoutCallingPlayerEndpoint() = runBlocking {
        val shared = SharedWatchReads()
        val ctx = RequestContext(language = "en", region = "US", generation = 7L)
        val details = PlayerDetails(
            videoId = "dQw4w9WgXcQ",
            title = "Shared Title",
            author = "Shared Author",
            channelId = "UCuAXFkgsw1L7xaCfnd5JJOw",
            description = "Shared Desc",
            durationSeconds = 212L,
            viewCount = 1_500_000L,
            thumbnail = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            liveContent = false,
            live = false,
        )
        shared.publishPlayerDetails("dQw4w9WgXcQ", ctx, details)

        assertEquals(details, shared.playerDetails("dQw4w9WgXcQ", ctx))
        // Different generation must not reuse cached details.
        assertEquals(null, shared.playerDetails("dQw4w9WgXcQ", ctx.copy(generation = 8L)))
        shared.clear()
        assertEquals(null, shared.playerDetails("dQw4w9WgXcQ", ctx))
    }

    @Test fun publishedPlaybackDetailsContainOnlyPublicMetadata() {
        val shared = SharedWatchReads()
        val issued = details()
        shared.publishPlayerDetails(videoId, context, issued)
        assertEquals(issued.copy(tracking = null), shared.playerDetails(videoId, context))
        assertNotNull(issued.tracking)
        shared.publishPlayerDetails("another-id", context, issued)
        assertNull(shared.playerDetails("another-id", context))
    }

    @Test fun watchJoinsTheStartedPlaybackResolveWithoutAnotherPlayerRequest() = runBlocking {
        val shared = SharedWatchReads()
        val producer = shared.beginPlayerDetails(videoId, context)
        val fixture = fixture(shared)
        val watch = async(Dispatchers.Default) { fixture.repository.watch(videoId) }
        assertTrue(withContext(Dispatchers.IO) { fixture.nextStarted.await(3, TimeUnit.SECONDS) })
        shared.completePlayerDetails(producer, details())
        val page = withTimeout(3_000) { watch.await() }
        assertEquals(listOf("next"), fixture.calls.toList())
        assertEquals("Page title", page.video.title)
        assertEquals("https://i.ytimg.com/thumb.jpg", page.video.artwork)
        assertNull(page.video.tracking)
    }

    @Test fun failedPlaybackResolveFallsBackToTheOriginalDetailsRequest() = runBlocking {
        val shared = SharedWatchReads()
        val producer = shared.beginPlayerDetails(videoId, context)
        val fixture = fixture(shared)
        val watch = async(Dispatchers.Default) { fixture.repository.watch(videoId) }
        assertTrue(withContext(Dispatchers.IO) { fixture.nextStarted.await(3, TimeUnit.SECONDS) })
        shared.abandonPlayerDetails(producer)
        withTimeout(3_000) { watch.await() }
        assertEquals(listOf("next", "player").sorted(), fixture.calls.sorted())
    }

    @Test fun missingOrWrongVideoDetailsReleaseTheWaiter() = runBlocking {
        for (answer in listOf(null, details().copy(videoId = "bcdefghijkl"))) {
            val shared = SharedWatchReads()
            val producer = shared.beginPlayerDetails(videoId, context)
            val prepared = shared.preparePlayerDetails(videoId, context, fresh = false) as SharedWatchReads.PreparedDetails.Waiting
            shared.completePlayerDetails(producer, answer)
            assertNull(withTimeout(3_000) { prepared.response.await() })
            assertNull(shared.playerDetails(videoId, context))
        }
    }

    @Test fun cancellingWatchDoesNotCancelThePlaybackOwner() = runBlocking {
        val shared = SharedWatchReads()
        val producer = shared.beginPlayerDetails(videoId, context)!!
        val fixture = fixture(shared)
        val watch = async(Dispatchers.Default) { fixture.repository.watch(videoId) }
        assertTrue(withContext(Dispatchers.IO) { fixture.nextStarted.await(3, TimeUnit.SECONDS) })
        watch.cancelAndJoin()
        assertTrue(producer.flight.response.isActive)
        shared.completePlayerDetails(producer, details())
        assertEquals("Extracted", shared.playerDetails(videoId, context)?.title)
        assertEquals(0, fixture.calls.count { it == "player" })
    }

    @Test fun waitingForPlaybackLeavesWorkersAvailableForUnrelatedReads() = runBlocking {
        val shared = SharedWatchReads()
        val producer = shared.beginPlayerDetails(videoId, context)
        val fixture = fixture(shared)
        val waiters = List(12) { async(Dispatchers.Default) { fixture.repository.watch(videoId) } }
        assertTrue(withContext(Dispatchers.IO) { fixture.nextStarted.await(3, TimeUnit.SECONDS) })
        assertEquals("available", withTimeout(3_000) { fixture.client.read { _, _ -> "available" } })
        shared.completePlayerDetails(producer, details())
        withTimeout(3_000) { waiters.forEach { it.await() } }
        assertEquals(0, fixture.calls.count { it == "player" })
    }

    @Test fun clearReleasesWaitersAndFencesALateOldProducer() = runBlocking {
        val shared = SharedWatchReads()
        val old = shared.beginPlayerDetails(videoId, context)!!
        val waiting = shared.preparePlayerDetails(videoId, context, fresh = false) as SharedWatchReads.PreparedDetails.Waiting
        shared.clear()
        assertNull(waiting.response.await())
        val current = shared.beginPlayerDetails(videoId, context)!!
        shared.completePlayerDetails(old, details("Old"))
        assertTrue(current.flight.response.isActive)
        assertNull(shared.playerDetails(videoId, context))
        shared.completePlayerDetails(current, details("Current"))
        assertEquals("Current", shared.playerDetails(videoId, context)?.title)
    }

    @Test fun anotherIdentityLocaleOrGenerationCannotJoinTheFlight() {
        val shared = SharedWatchReads()
        val producer = shared.beginPlayerDetails(videoId, context)
        for (other in listOf(context.copy(visitor = "other"), context.copy(generation = 8),
            context.copy(language = "zh"), context.copy(region = "CN"))) {
            assertNull(shared.preparePlayerDetails(videoId, other, fresh = false))
        }
        assertNull(shared.preparePlayerDetails("bcdefghijkl", context, fresh = false))
        shared.abandonPlayerDetails(producer)
    }

    @Test fun failingAnotherProducerCannotAbandonTheOriginalOwner() {
        val shared = SharedWatchReads()
        val owner = shared.beginPlayerDetails(videoId, context)!!
        val other = shared.beginPlayerDetails(videoId, context)!!
        shared.abandonPlayerDetails(other)
        assertTrue(owner.flight.response.isActive)
        shared.completePlayerDetails(other, details())
        assertTrue(owner.flight.response.isCompleted)
        shared.abandonPlayerDetails(owner)
        assertEquals("Extracted", shared.playerDetails(videoId, context)?.title)
    }

    @Test fun freshDetailsIgnoreTheCompletedCacheAndCanJoinANewResolve() {
        val shared = SharedWatchReads()
        shared.publishPlayerDetails(videoId, context, details("Cached"))
        assertNull(shared.preparePlayerDetails(videoId, context, fresh = true))
        val producer = shared.beginPlayerDetails(videoId, context)
        assertTrue(shared.preparePlayerDetails(videoId, context, fresh = true) is SharedWatchReads.PreparedDetails.Waiting)
        shared.abandonPlayerDetails(producer)
    }

    @Test fun actualNativePlaybackPublishesPublicMetadataToTheOriginalAccountFlight() = runBlocking {
        val account = context.copy(accountId = "account", webSession = WebSession("SAPISID=test"))
        val shared = SharedWatchReads()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val playback = playback(shared, account)
        val extraction = async(Dispatchers.Default) {
            playback.resolve(videoId, extractionContext(account) { headers ->
                assertNull(headers["Cookie"])
                started.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                playable()
            }, null, false, emptySet())
        }
        try {
            assertTrue(withContext(Dispatchers.IO) { started.await(3, TimeUnit.SECONDS) })
            val waiting = shared.preparePlayerDetails(videoId, account, false) as SharedWatchReads.PreparedDetails.Waiting
            assertNull(shared.preparePlayerDetails(videoId, account.anonymous(), false))
            release.countDown()
            withTimeout(3_000) { extraction.await() }
            val received = withTimeout(3_000) { waiting.response.await() }
            assertEquals(videoId, received?.videoId)
            assertNull(received?.tracking)
        } finally { release.countDown() }
    }

    @Test fun actualResolveFailureReleasesItsRegisteredWaiter() = runBlocking {
        val shared = SharedWatchReads()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val extraction = async(Dispatchers.Default) {
            runCatching { playback(shared, context).resolve(videoId, extractionContext(context) {
                started.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                error("Injected failure")
            }, null, false, emptySet()) }
        }
        try {
            assertTrue(withContext(Dispatchers.IO) { started.await(3, TimeUnit.SECONDS) })
            val waiting = shared.preparePlayerDetails(videoId, context, false) as SharedWatchReads.PreparedDetails.Waiting
            release.countDown()
            assertTrue(withTimeout(3_000) { extraction.await() }.isFailure)
            assertNull(withTimeout(3_000) { waiting.response.await() })
            assertNull(shared.preparePlayerDetails(videoId, context, false))
        } finally { release.countDown() }
    }

    private fun playback(shared: SharedWatchReads, captured: RequestContext) = MscPlayback(
        object : SignatureSolver {
            override fun signatureTimestamp(playerUrl: String, context: ExtractionContext) = 1
            override fun solve(playerUrl: String, signatures: Set<String>, throttles: Set<String>, context: ExtractionContext) =
                SignatureSolver.Solutions(emptyMap(), emptyMap())
        }, object : PoTokenMinter {
            override fun mint(request: PoTokenMinter.TokenRequest, context: ExtractionContext): PoTokenMinter.Token = error("Native playback needs no token")
            override fun invalidate(scope: String) {}
        }, { captured }, shared)

    private fun playable() = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$videoId","title":"Extracted","lengthSeconds":"10"},
        "streamingData":{"adaptiveFormats":[{"itag":137,"mimeType":"video/mp4","height":1080,"url":"https://media.example.test/video"},
        {"itag":140,"mimeType":"audio/mp4","url":"https://media.example.test/audio"}]},
        "playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"https://www.youtube.com/api/stats/playback?issuer=anonymous"}}}"""

    private fun extractionContext(captured: RequestContext, reply: (Map<String, List<String>>) -> String): ExtractionContext {
        val snapshot = YoutubeWebSession("session", if (captured.signedIn) WebAccount.AUTHENTICATED else WebAccount.ANONYMOUS,
            0, null, null, null, captured.visitor, "ua", 0, null, "native-session", JsonObject(emptyMap()), captured,
            SessionCredentials { captured.webSession?.cookies.orEmpty() })
        val transport = object : ExtractionTransport {
            override fun get(context: ExtractionContext, url: String, headers: Map<String, List<String>>): PageResponse = error("Native playback needs no document")
            override fun post(context: ExtractionContext, url: String, headers: Map<String, List<String>>, body: ByteArray) =
                PageResponse(200, emptyMap(), reply(headers), url)
        }
        return ExtractionContext(snapshot, transport, false, false, true, "", System.nanoTime() + TimeUnit.SECONDS.toNanos(10), { true },
            object : EngineDiagnostics {
                override fun event(stage: String, profile: String, detail: String, elapsedMillis: Long, httpStatus: Int) {}
            })
    }

    private class Fixture(val repository: MediaWatchRepository, val client: MediaClient,
        val calls: CopyOnWriteArrayList<String>, val nextStarted: CountDownLatch)

    private fun fixture(shared: SharedWatchReads): Fixture {
        val calls = CopyOnWriteArrayList<String>()
        val nextStarted = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val route = chain.request().url.encodedPath.substringAfterLast('/')
            calls += route
            if (route == "next") nextStarted.countDown()
            val body = if (route == "next") """{"videoDetails":{"videoId":"$videoId","title":"Page title","author":"Page author","channelId":"UCowner"}}"""
            else """{"videoDetails":{"videoId":"$videoId","title":"Fallback player"}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val client = MediaClient(http) { context }
        return Fixture(MediaWatchRepository(client, shared), client, calls, nextStarted)
    }
}
