package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.subscriptions.data.SubscriptionsFilter
import com.hhst.youtubelite.subscriptions.domain.SubscribedChannel
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ContentBrowseReuseTest {
    private val identity = catalogAccountContext(7)
    private val subscriptionBody = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
        {"tabRenderer":{"title":"Ada","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"channel-filter"}},
        "presentationStyle":{"style":"NEW_CONTENT"}}}]}},
        "videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Video"}}}"""
    private val channelBody = """{"metadata":{"channelMetadataRenderer":{"title":"Ada","externalId":"UC_x5XG1OV2P6uZZ5FSM9Ttw"}},
        "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"title":"Home","tabIdentifier":"home","selected":true,"content":{"items":[]}}},
        {"tabRenderer":{"title":"Videos","tabIdentifier":"videos","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"videos"}}}},
        {"tabRenderer":{"title":"Shorts","tabIdentifier":"shorts","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"shorts"}}}},
        {"tabRenderer":{"title":"Live","tabIdentifier":"streams","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"live"}}}},
        {"tabRenderer":{"title":"Playlists","tabIdentifier":"playlists","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"playlists"}}}}]}}}"""
    private val rows = """{"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Video"}},
        "playlistRenderer":{"playlistId":"PLada","title":{"simpleText":"Playlist"}}}"""

    private class Harness(initial: RequestContext, reply: (String, String) -> Pair<Int, String>) {
        val context = AtomicReference(initial)
        val session = CatalogTestSession { context.get() }
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            requests += request.url.encodedPath to body
            val (code, text) = reply(request.url.encodedPath, body)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(text.toResponseBody()).build()
        }.build(), { context.get() })
    }

    @Test fun landingEndpointsRemoveTheRepeatedHomeAndHandleResolution() = runBlocking {
        val h = Harness(identity) { path, body -> 200 to when {
            path.endsWith("resolve_url") -> """{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw"}}"""
            body.contains("\"params\"") -> rows
            else -> channelBody
        } }
        val repository = MediaChannelRepository(h.client, MediaPostRepository(h.client), session = h.session)
        val opened = repository.channel("@ada")
        assertEquals(2, h.requests.size) // resolve + landing
        assertEquals("abcdefghijk", repository.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened).videos.single().id)
        assertEquals("abcdefghijk", repository.shorts("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened).shorts.single().id)
        assertEquals("abcdefghijk", repository.live("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened).past.single().id)
        assertEquals("PLada", repository.playlists("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened).playlists.single().id)
        assertEquals(6, h.requests.size) // one request per deferred tab, no resolve/home repeats
        assertEquals(1, h.requests.count { it.first.endsWith("resolve_url") })
        assertEquals(1, h.requests.count { it.first.endsWith("browse") && !it.second.contains("\"params\"") })
        repository.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", null)
        assertEquals(8, h.requests.size) // compatibility entry still discovers its own endpoint
    }

    @Test fun aLandingFromAnotherIdentityOrRepositoryCannotSupplyEndpoints() = runBlocking {
        val changes = listOf(identity.copy(accountId = "other"), identity.copy(webSession = WebSession("SAPISID=renewed")),
            identity.copy(generation = 8), identity.copy(visitor = "other"), identity.copy(language = "de"))
        for (changed in changes) {
            val h = Harness(identity) { _, body -> 200 to if (body.contains("\"params\"")) rows else channelBody }
            val repository = MediaChannelRepository(h.client, MediaPostRepository(h.client), session = h.session)
            val opened = repository.channel("UC_x5XG1OV2P6uZZ5FSM9Ttw")
            h.context.set(changed)
            assertTrue(runCatching { repository.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened) }.exceptionOrNull() is CancellationException)
            assertTrue(runCatching { repository.searchVideos("UC_x5XG1OV2P6uZZ5FSM9Ttw", "lesson", opened) }.exceptionOrNull() is CancellationException)
            assertTrue(runCatching { repository.posts("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened) }.exceptionOrNull() is CancellationException)
            assertEquals(1, h.requests.size)
            val other = MediaChannelRepository(h.client, MediaPostRepository(h.client), session = h.session)
            assertTrue(runCatching { other.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened) }.exceptionOrNull() is CancellationException)
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun openedChannelReusesItsPostAndSearchRoutesWithoutReloadingTheLanding() = runBlocking {
        val id = "UC_x5XG1OV2P6uZZ5FSM9Ttw"
        val postTab = """,{"tabRenderer":{"title":"Posts","tabIdentifier":"community","endpoint":{"browseEndpoint":{"browseId":"$id","params":"posts"}}}}"""
        val landing = channelBody.removeSuffix("]}}}") + postTab + "]}}}"
        val post = """{"contents":[{"backstagePostRenderer":{"postId":"Ugexample","contentText":{"simpleText":"Announcement"},
            "authorEndpoint":{"browseEndpoint":{"browseId":"$id"}},"authorText":{"simpleText":"Ada"}}}]}"""
        val h = Harness(identity) { _, body -> 200 to when {
            body.contains("\"query\"") -> rows
            body.contains("\"params\":\"posts\"") -> post
            else -> landing
        } }
        val postReader = MediaPostRepository(h.client, h.session)
        val repository = MediaChannelRepository(h.client, postReader, h.session)
        val opened = repository.channel(id)
        assertEquals(1, h.requests.size)
        assertEquals("Ugexample", repository.posts(id, opened).posts.single().identity.postId)
        assertEquals("abcdefghijk", repository.searchVideos(id, "lesson", opened).videos.single().id)
        assertEquals(3, h.requests.size)
        assertEquals(1, h.requests.count { !it.second.contains("\"params\"") })
        val foreign = MediaChannelRepository(h.client, postReader, h.session)
        assertTrue(runCatching { foreign.posts(id, opened) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { foreign.searchVideos(id, "lesson", opened) }.exceptionOrNull() is CancellationException)
        assertEquals(3, h.requests.size)
    }

    @Test fun aDeferredFailureRetriesOnlyItsEndpointAndAnAbsentTabNeedsNoRequest() = runBlocking {
        var failed = false
        val h = Harness(identity) { _, body ->
            if (!body.contains("\"params\"")) 200 to channelBody
            else if (!failed) { failed = true; 403 to "{}" }
            else 200 to rows
        }
        val repository = MediaChannelRepository(h.client, MediaPostRepository(h.client), session = h.session)
        val opened = repository.channel("UC_x5XG1OV2P6uZZ5FSM9Ttw")
        try { repository.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened); fail("expected rejected tab") } catch (_: MediaException) { }
        assertEquals("Ada", opened.profile.name)
        assertEquals("abcdefghijk", repository.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened).videos.single().id)
        assertEquals(3, h.requests.size)
        val empty = Harness(identity) { _, _ -> 200 to """{"contents":{"tabRenderer":{"title":"Home","tabIdentifier":"home","selected":true,"content":{"items":[]}}}}""" }
        val noTabs = MediaChannelRepository(empty.client, MediaPostRepository(empty.client), session = empty.session)
        assertTrue(noTabs.shorts("UC_x5XG1OV2P6uZZ5FSM9Ttw", noTabs.channel("UC_x5XG1OV2P6uZZ5FSM9Ttw")).shorts.isEmpty())
        assertEquals(1, empty.requests.size)
    }

    @Test fun subscriptionsPairInEitherOrderAndEveryNewPairIsFresh() = runBlocking {
        for (directoryFirst in listOf(false, true)) {
            var clock = 0L
            val h = Harness(identity) { _, _ -> 200 to subscriptionBody }
            val repository = MediaSubscriptionsRepository(h.client, now = { clock }, session = h.session)
            repeat(5) { round ->
                if (directoryFirst) {
                    assertTrue(repository.subscribedChannelsPage().channels.single().hasNewContent)
                    assertEquals("abcdefghijk", repository.subscriptions(SubscriptionsFilter.All).items.single().id)
                } else {
                    repository.subscriptions(SubscriptionsFilter.All)
                    assertEquals("channel-filter", repository.subscribedChannelsPage().channels.single().subscriptionParams)
                }
                assertEquals(round + 1, h.requests.size)
            }
            repository.subscriptions(SubscriptionsFilter.All)
            repository.subscriptions(SubscriptionsFilter.All)
            assertEquals(7, h.requests.size) // same consumer never reuses its own completed read
            clock = 1_001
            repository.subscribedChannelsPage()
            assertEquals(8, h.requests.size) // foreground directory cannot reuse an old feed
        }
    }

    @Test fun identitiesChannelParamsAndCursorsNeverJoinTheGlobalInitialRead() = runBlocking {
        val changes = listOf(identity.copy(accountId = "other"), identity.copy(webSession = WebSession("SAPISID=renewed")),
            identity.copy(generation = 8), identity.copy(visitor = "other"), identity.copy(region = "DE"),
            identity.copy(onBehalfOfUser = "brand"))
        for (changed in changes) {
            val h = Harness(identity) { _, _ -> 200 to subscriptionBody }
            val repository = MediaSubscriptionsRepository(h.client, session = h.session)
            repository.subscriptions(SubscriptionsFilter.All)
            h.context.set(changed)
            repository.subscribedChannelsPage()
            assertEquals(2, h.requests.size)
        }
        val h = Harness(identity) { _, _ -> 200 to subscriptionBody }
        val repository = MediaSubscriptionsRepository(h.client, session = h.session)
        repository.subscriptions(SubscriptionsFilter.All)
        repository.channelSubscriptions(SubscribedChannel("UC_x5XG1OV2P6uZZ5FSM9Ttw", "Ada", "", "", subscriptionParams = "specific"), SubscriptionsFilter.All)
        assertTrue(runCatching { repository.subscriptions(SubscriptionsFilter.All, "cursor") }.exceptionOrNull() is CancellationException)
        assertEquals(2, h.requests.size)
        assertTrue(h.requests[1].second.contains("\"params\":\"specific\""))
    }

    @Test fun cookieDirectoryKeepsItsIndependentGuideRequest() = runBlocking {
        val h = Harness(identity.copy(webSession = WebSession("SAPISID=fixture"))) { path, _ ->
            200 to if (path.endsWith("guide")) """{"guideEntryRenderer":{"title":{"simpleText":"Ada"},
                "navigationEndpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw"}}}}""" else rows
        }
        val repository = MediaSubscriptionsRepository(h.client, session = h.session)
        repository.subscriptions(SubscriptionsFilter.All)
        assertEquals("UC_x5XG1OV2P6uZZ5FSM9Ttw", repository.subscribedChannelsPage().channels.single().channelId)
        assertEquals(listOf("browse", "guide"), h.requests.map { it.first.substringAfterLast('/') })
    }

    @Test fun aWaitingDirectorySuspendsWithoutHoldingAWorkerAndSurvivesOwnerCancellation() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requestNumber = AtomicInteger()
        val h = Harness(identity) { _, _ ->
            if (requestNumber.incrementAndGet() == 1) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            200 to subscriptionBody
        }
        val repository = MediaSubscriptionsRepository(h.client, session = h.session)
        val feed = async(Dispatchers.Default) { repository.subscriptions(SubscriptionsFilter.All) }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        val directory = async(Dispatchers.Default) { repository.subscribedChannelsPage() }
        val workersEntered = CountDownLatch(3)
        val releaseWorkers = CountDownLatch(1)
        val probes = List(3) { async(Dispatchers.Default) { h.client.read { _, _ ->
            workersEntered.countDown(); releaseWorkers.await(5, TimeUnit.SECONDS)
        } } }
        try {
            assertTrue("waiting consumer must leave all other workers usable", workersEntered.await(3, TimeUnit.SECONDS))
        } finally { releaseWorkers.countDown() }
        probes.awaitAll()
        feed.cancelAndJoin()
        release.countDown()
        assertEquals("UC_x5XG1OV2P6uZZ5FSM9Ttw", withTimeout(5_000) { directory.await() }.channels.single().channelId)
        assertEquals(2, h.requests.size)
    }

    @Test fun aFailedFeedDoesNotPoisonTheIndependentDirectoryOrTheNextRefresh() = runBlocking {
        var count = 0
        val h = Harness(identity) { _, _ -> if (++count == 1) 403 to "{}" else 200 to subscriptionBody }
        val repository = MediaSubscriptionsRepository(h.client, session = h.session)
        try { repository.subscriptions(SubscriptionsFilter.All); fail("expected HTTP failure") } catch (_: MediaException) { }
        assertEquals("UC_x5XG1OV2P6uZZ5FSM9Ttw", repository.subscribedChannelsPage().channels.single().channelId)
        repository.subscriptions(SubscriptionsFilter.All)
        assertEquals(2, h.requests.size)
    }
}
