package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.subscriptions.data.SubscriptionsFilter
import com.hhst.youtubelite.subscriptions.domain.SubscribedChannel
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.home.domain.FeedMenuAction
import com.hhst.youtubelite.home.domain.FeedMenuEndpoint
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaSubscriptionsRepositoryTest {
    private val channel = SubscribedChannel("UCYrxIIlUsH2xrWiQowOFqHw", "Selected", "avatar", "",
        subscriptionParams = "server-channel-filter")

    @Test fun deferredMenuIssuesTheTokenUsedByOneFeedbackWrite() = runBlocking {
        val calls = mutableListOf<Pair<String, String>>()
        val panel = """{"content":{"engagementPanelSectionListRenderer":{"content":{"listViewModel":{"listItems":
            [{"listItemViewModel":{"rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{"feedbackEndpoint":{
            "feedbackToken":"subscriptions-panel-token","uiActions":{"hideEnclosingContainer":true}}}}}}}}]}}}}}"""
        val context = catalogAccountContext(7, "subscriptions")
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls += request.url.encodedPath.substringAfterLast('/') to Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            assertTrue(request.header("Authorization")!!.startsWith("SAPISIDHASH "))
            val body = when (calls.last().first) {
                "get_panel" -> panel
                "feedback" -> """{"feedbackResponses":[{"isProcessed":true}]}"""
                else -> error("Unexpected route")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val repository = MediaSubscriptionsRepository(MediaClient(http) { context }, session = CatalogTestSession { context })
        val video = FeedItem.Video("video", "Title", "Author", "", "", "", channel.channelId,
            feedbackGeneration = context.generation, menuEndpoint = FeedMenuEndpoint("menu", "issued-params"))
        val resolved = repository.menu(video)
        assertEquals("subscriptions-panel-token", resolved.notInterestedToken)
        assertEquals(resolved, repository.menu(video))
        repository.feedback(resolved, FeedMenuAction.NotInterested)
        assertEquals(listOf("get_panel", "feedback"), calls.map { it.first })
        assertTrue(calls.last().second.contains("subscriptions-panel-token"))
    }

    @Test fun channelFeedUsesTheServerFilterAndContinuationInsteadOfFilteringTheCombinedFeed() = runBlocking {
        val requests = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            assertTrue(request.url.encodedPath.endsWith("/browse"))
            val cards = """{"videoRenderer":{"videoId":"selected","channelId":"${channel.channelId}","title":{"simpleText":"Selected video"}}},
                {"videoRenderer":{"videoId":"unlinked","title":{"simpleText":"Unlinked author in channel feed"}}},
                {"videoRenderer":{"videoId":"other","channelId":"UCother","title":{"simpleText":"Other channel"}}}"""
            val initial = """{"contents":{"richGridRenderer":{"contents":[$cards,
                {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"channel-cursor"}}}}
            ]}}}"""
            val response = if (requests.last().contains("\"continuation\"")) catalogContinuationFixture(initial) else initial
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val repo = MediaSubscriptionsRepository(MediaClient(http) { catalogAccountContext() }, session = CatalogTestSession { catalogAccountContext() })
        val page = repo.channelSubscriptions(channel, SubscriptionsFilter.All)
        assertEquals(listOf("selected", "unlinked"), page.items.map { it.id })
        assertEquals(channel.channelId, page.items.first().channelId)
        assertTrue(page.items.last().channelId.isBlank())
        assertEquals("Selected", page.items.last().author)
        assertTrue(requests.single().contains("\"browseId\":\"FEsubscriptions\""))
        assertTrue(requests.single().contains("\"params\":\"server-channel-filter\""))
        repo.channelSubscriptions(channel, SubscriptionsFilter.All, requireNotNull(page.nextKey))
        assertTrue(requests.last().contains("\"continuation\":\"channel-cursor\""))
        assertFalse(requests.last().contains("\"browseId\""))
        assertEquals(2, requests.size)
    }

    @Test fun aSignedOutChannelFeedNeverSendsAnAccountRequest() = runBlocking {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { calls++; error("must not send") }.build()
        val repo = MediaSubscriptionsRepository(MediaClient(http) { RequestContext() }, session = CatalogTestSession())
        try {
            repo.channelSubscriptions(channel, SubscriptionsFilter.All)
            fail("Expected sign-in failure")
        } catch (failure: MediaException) {
            assertEquals(RequestFailure.AUTH, failure.failure.kind)
        }
        assertEquals(0, calls)
    }

    @Test fun anUnrecognizedFeedUsesTheEmptyStateOnlyWhenTheDirectoryProvesIt() = runBlocking {
        val empty = """{"contents":{"gridRenderer":{"items":[]}}}"""
        val nonempty = """{"contents":{"gridRenderer":{"items":[{"gridChannelRenderer":{"channelId":"${channel.channelId}"}}]}}}"""
        for ((directory, isEmpty) in listOf(empty to true, nonempty to false, "{}" to false)) {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val fields = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                val response = when {
                    request.url.encodedPath.endsWith("/guide") -> "{}"
                    fields.contains("\"browseId\":\"FEchannels\"") -> directory
                    fields.contains("\"browseId\":\"FEsubscriptions\"") -> "{}"
                    else -> error("Unexpected route")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(response.toResponseBody()).build()
            }.build()
            val repository = MediaSubscriptionsRepository(MediaClient(http) { catalogAccountContext() },
                session = CatalogTestSession { catalogAccountContext() })
            val result = runCatching { repository.subscriptions(SubscriptionsFilter.All) }
            if (isEmpty) {
                assertTrue(result.getOrThrow().items.isEmpty())
                assertNull(result.getOrThrow().nextKey)
            } else {
                assertEquals("unknown_browse_page", (result.exceptionOrNull() as? MediaException)?.failure?.code)
            }
        }
    }
}
