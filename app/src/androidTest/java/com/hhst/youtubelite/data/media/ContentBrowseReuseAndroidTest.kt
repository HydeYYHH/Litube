package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.subscriptions.data.SubscriptionsFilter
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.loadBrowse
import com.liskovsoft.youtubeapi.videoinfo.V2.loadSubscribedChannelsPage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** App repository -> MSC -> MediaClient -> actual loopback sockets; no public requests. */
class ContentBrowseReuseAndroidTest {
    private val identity = catalogAccountContext(7)
    private val subscriptions = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{
        "title":"Ada","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"channel-filter"}},
        "presentationStyle":{"style":"NEW_CONTENT"}}}]}},"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Video"}}}"""
    private val home = """{"metadata":{"channelMetadataRenderer":{"title":"Ada","externalId":"UC_x5XG1OV2P6uZZ5FSM9Ttw"}},
        "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"title":"Home","tabIdentifier":"home","selected":true,"content":{"items":[]}}},
        {"tabRenderer":{"title":"Videos","tabIdentifier":"videos","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"videos"}}}},
        {"tabRenderer":{"title":"Shorts","tabIdentifier":"shorts","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"shorts"}}}},
        {"tabRenderer":{"title":"Live","tabIdentifier":"streams","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"live"}}}},
        {"tabRenderer":{"title":"Playlists","tabIdentifier":"playlists","endpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"playlists"}}}}]}}}"""
    private val rows = """{"contents":{"richGridRenderer":{"contents":[
        {"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Video"}}},
        {"playlistRenderer":{"playlistId":"PLada","title":{"simpleText":"Playlist"}}},
        {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"next-page"}}}}
    ]}}}"""

    private fun client(server: MockWebServer, context: () -> RequestContext) = MediaClient(
        OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).addInterceptor { chain ->
            val request = chain.request()
            chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
        }.build(), context)

    @Test fun repeatedChannelVisitsUseOneLandingAndOneRequestPerDeferredTab() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = JSONObject(request.body.clone().readUtf8())
                    return MockResponse().setBody(when {
                        request.path!!.endsWith("resolve_url") -> """{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw"}}"""
                        body.has("continuation") -> """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[]}}]}"""
                        body.has("params") -> rows
                        else -> home
                    })
                }
            }
            val context = AtomicReference(identity)
            val client = client(server) { context.get() }
            val repository = MediaChannelRepository(client, MediaPostRepository(client), session = CatalogTestSession { context.get() })
            repository.channel("UC_x5XG1OV2P6uZZ5FSM9Ttw")
            repository.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", null)
            assertEquals(3, server.requestCount)
            repeat(3) { server.takeRequest(2, TimeUnit.SECONDS)!! }
            repeat(2) {
                val before = server.requestCount
                val opened = repository.channel("@ada")
                val videos = repository.videos(opened.profile.channelId, opened)
                assertEquals("abcdefghijk", videos.videos.single().id)
                assertNotNull(videos.nextKey)
                assertNotEquals("next-page", videos.nextKey)
                assertEquals("abcdefghijk", repository.shorts("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened).shorts.single().id)
                assertEquals("abcdefghijk", repository.live("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened).past.single().id)
                assertEquals("PLada", repository.playlists("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened).playlists.single().id)
                assertNull(repository.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", videos.nextKey).nextKey)
                assertEquals(7, server.requestCount - before) // resolve + home + four tabs + continuation
                val requests = List(7) { server.takeRequest(2, TimeUnit.SECONDS)!! }
                assertEquals(1, requests.count { it.path!!.endsWith("resolve_url") })
                val browse = requests.filter { it.path!!.endsWith("browse") }.map { JSONObject(it.body.readUtf8()) }
                assertEquals(1, browse.count { !it.has("params") && !it.has("continuation") })
                assertEquals(setOf("videos", "shorts", "live", "playlists"), browse.filter { it.has("params") }.map { it.getString("params") }.toSet())
                assertEquals("next-page", browse.single { it.has("continuation") }.getString("continuation"))
            }
            val opened = repository.channel("UC_x5XG1OV2P6uZZ5FSM9Ttw")
            context.set(catalogAccountContext(8, "other"))
            val before = server.requestCount
            assertTrue(runCatching { repository.videos("UC_x5XG1OV2P6uZZ5FSM9Ttw", opened) }.exceptionOrNull() is CancellationException)
            assertEquals(0, server.requestCount - before)
        }
    }

    @Test fun subscriptionPairsShareOneBrowseAcrossCallOrdersAndIdentityChanges() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setBody(
                    if (request.path.orEmpty().endsWith("guide")) """{"guideEntryRenderer":{"title":{"simpleText":"Ada"},
                        "navigationEndpoint":{"browseEndpoint":{"browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw"}}}}""" else subscriptions)
            }
            val context = AtomicReference(identity)
            var clock = 0L
            val client = client(server) { context.get() }
            client.read { session, http -> loadBrowse("FEsubscriptions", session, http = http).requireValue() }
            client.read { session, http -> loadSubscribedChannelsPage(session, http = http).requireValue() }
            assertEquals(2, server.requestCount)
            repeat(2) { server.takeRequest(2, TimeUnit.SECONDS)!! }
            val repository = MediaSubscriptionsRepository(client, now = { clock }, session = CatalogTestSession { context.get() })
            repeat(3) { round ->
                val before = server.requestCount
                when (round) {
                    0 -> { repository.subscriptions(SubscriptionsFilter.All); repository.subscribedChannelsPage() }
                    1 -> { repository.subscribedChannelsPage(); repository.subscriptions(SubscriptionsFilter.All) }
                    else -> coroutineScope {
                        val feed = async { repository.subscriptions(SubscriptionsFilter.All) }
                        val directory = async { repository.subscribedChannelsPage() }
                        assertEquals("abcdefghijk", feed.await().items.single().id)
                        assertTrue(directory.await().channels.single().hasNewContent)
                    }
                }
                assertEquals(1, server.requestCount - before)
                val request = server.takeRequest(2, TimeUnit.SECONDS)!!
                val body = JSONObject(request.body.readUtf8())
                assertEquals("FEsubscriptions", body.getString("browseId"))
                assertFalse(body.has("params")); assertFalse(body.has("continuation"))
            }
            var before = server.requestCount
            repository.subscriptions(SubscriptionsFilter.All)
            repository.subscriptions(SubscriptionsFilter.All)
            assertEquals(2, server.requestCount - before)
            clock += 1_001
            repository.subscribedChannelsPage()
            assertEquals(3, server.requestCount - before) // no old-feed reuse on directory refresh
            repository.subscriptions(SubscriptionsFilter.All) // pair the just-refreshed directory
            repository.subscriptions(SubscriptionsFilter.All) // leave an unpaired feed
            context.set(catalogAccountContext(8, "brand"))
            before = server.requestCount
            repository.subscribedChannelsPage()
            assertEquals(1, server.requestCount - before)
        }
    }

    @Test fun aCancelledOwnerLeavesItsWaitingDirectoryUsable() = joinedDirectorySurvivesOwnerExit(cancelOwner = true)

    @Test fun aRejectedOwnerLeavesItsWaitingDirectoryUsable() = joinedDirectorySurvivesOwnerExit(cancelOwner = false)

    private fun joinedDirectorySurvivesOwnerExit(cancelOwner: Boolean) = runBlocking<Unit> {
        MockWebServer().use { server ->
            val firstRequest = CountDownLatch(1)
            val release = CountDownLatch(1)
            val requests = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (requests.incrementAndGet() == 1) {
                        firstRequest.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        return MockResponse().setResponseCode(403).setBody("{}")
                    }
                    return MockResponse().setBody(subscriptions)
                }
            }
            val directoryAcquired = CountDownLatch(1)
            val contextReads = AtomicInteger()
            val repository = MediaSubscriptionsRepository(client(server) {
                // Owner checks at admission and before HTTP; joiner checks at admission and completion.
                if (contextReads.incrementAndGet() == 4) directoryAcquired.countDown()
                identity
            }, session = CatalogTestSession { identity })
            val owner = async(Dispatchers.Default) { runCatching { repository.subscriptions(SubscriptionsFilter.All) } }
            assertTrue(firstRequest.await(3, TimeUnit.SECONDS))
            val directory = async(Dispatchers.Default) { repository.subscribedChannelsPage() }
            try {
                assertTrue(directoryAcquired.await(3, TimeUnit.SECONDS))
                if (cancelOwner) owner.cancelAndJoin()
                release.countDown()
                if (!cancelOwner) assertTrue(owner.await().exceptionOrNull() is MediaException)
                assertEquals("UC_x5XG1OV2P6uZZ5FSM9Ttw", withTimeout(5_000) { directory.await() }.channels.single().channelId)
                assertEquals(2, server.requestCount)
                // A waiter fallback is intentionally not retained; refresh reads anew.
                repository.subscriptions(SubscriptionsFilter.All)
                assertEquals(3, server.requestCount)
            } finally { release.countDown(); owner.cancel(); directory.cancel() }
        }
    }
}
