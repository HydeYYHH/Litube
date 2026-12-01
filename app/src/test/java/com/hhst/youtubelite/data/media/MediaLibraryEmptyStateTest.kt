package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.subscriptions.data.SubscriptionsFilter
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLibraryEmptyStateTest {
    private fun client(context: RequestContext = catalogAccountContext(), reply: (String, String?) -> String): MediaClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
            val browseId = body["browseId"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotEmpty)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply(request.url.encodedPath.substringAfterLast('/'), browseId).toResponseBody()).build()
        }.build()
        return MediaClient(http) { context }
    }

    @Test fun noSubscriptionsIsAValidEmptyFeedAndDirectory() = runBlocking {
        val requests = mutableListOf<String>()
        val repository = MediaSubscriptionsRepository(client { path, browseId ->
            requests += browseId ?: path
            when (browseId) {
                "FEsubscriptions", "FEchannels" -> """{"contents":{"sectionListRenderer":{"contents":[
                    {"messageRenderer":{"text":{"simpleText":"No subscriptions"}}}
                ]}}}"""
                else -> { assertEquals("guide", path); """{"items":[]}""" }
            }
        }, session = CatalogTestSession { catalogAccountContext() })
        val feed = repository.subscriptions(SubscriptionsFilter.All)
        assertTrue(feed.items.isEmpty())
        assertNull(feed.nextKey)
        val directory = repository.subscribedChannelsPage()
        assertTrue(directory.channels.isEmpty())
        assertNull(directory.nextKey)
        assertEquals(listOf("FEsubscriptions", "guide", "FEchannels"), requests)
    }

    @Test fun aHistoryPromoOrExplicitEmptyListIsNotAnError() = runBlocking {
        for (body in listOf(
            """{"contents":{"sectionListRenderer":{"contents":[{"messageRenderer":{"text":{"simpleText":"Watch history is paused"}}}]}}}""",
            """{"contents":{"sectionListRenderer":{"contents":[]}}}""",
        )) {
            val repository = MediaLibraryRepository(client { path, browseId ->
                assertEquals("browse", path)
                assertEquals("FEhistory", browseId)
                body
            }, session = CatalogTestSession { catalogAccountContext() })
            val history = repository.history()
            assertTrue(history.entries.isEmpty())
            assertNull(history.nextKey)
        }
    }

    @Test fun anUnknownPageIsNotMisreportedAsAnEmptyAccount() = runBlocking {
        val media = client { _, _ -> """{"responseContext":{}}""" }
        val session = CatalogTestSession { catalogAccountContext() }
        val history = runCatching { MediaLibraryRepository(media, session = session).history() }.exceptionOrNull()
        val subscriptions = runCatching {
            MediaSubscriptionsRepository(media, session = session).subscriptions(SubscriptionsFilter.All)
        }.exceptionOrNull()
        assertEquals("unknown_browse_page", (history as MediaException).failure.code)
        assertEquals("unknown_browse_page", (subscriptions as MediaException).failure.code)
    }
}
