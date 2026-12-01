package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.post.data.FixturePostRepository
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaChannelSearchRepositoryTest {
    private val channelId = "UC_x5XG1OV2P6uZZ5FSM9Ttw"

    @Test fun searchRetainsShortsAndUsesTheChannelQueryAndIssuedContinuation() = checkSearch(withOpenedPage = true)

    @Test fun aDirectSearchOpensTheChannelAndUsesItsIssuedContinuation() = checkSearch(withOpenedPage = false)

    private fun checkSearch(withOpenedPage: Boolean) = runBlocking {
        val requests = mutableListOf<JsonObject>()
        val context = RequestContext(generation = 4)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            assertTrue(chain.request().url.encodedPath.endsWith("/browse"))
            val request = Json.parseToJsonElement(Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()).jsonObject
            requests += request
            val body = when (requests.size) {
                1 -> """{"metadata":{"channelMetadataRenderer":{"externalId":"$channelId","title":"Lessons"}},
                    "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,
                    "tabIdentifier":"home","content":{"sectionListRenderer":{"contents":[]}}}}]}}}"""
                2 -> """{"contents":{"richGridRenderer":{"contents":[
                    {"videoRenderer":{"videoId":"video-first","title":{"simpleText":"Video"}}},
                    {"reelItemRenderer":{"videoId":"short-first","headline":{"simpleText":"Short"}}},
                    {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"issued-next"}}}}
                ]}}}"""
                else -> """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
                    {"reelItemRenderer":{"videoId":"short-next","headline":{"simpleText":"Next short"}}}
                ]}}]}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val repository = MediaChannelRepository(MediaClient(http) { context }, FixturePostRepository(),
            session = CatalogTestSession { context })
        val result = if (withOpenedPage) repository.searchVideos(channelId, " lesson ", repository.channel(channelId))
            else repository.searchVideos(channelId, " lesson ")
        assertEquals(listOf("video-first", "short-first"), result.videos.map { it.id })
        assertEquals(channelId, requests[1]["browseId"]?.jsonPrimitive?.content)
        assertEquals("lesson", requests[1]["query"]?.jsonPrimitive?.content)
        assertTrue(requireNotNull(requests[1]["params"]).jsonPrimitive.content.isNotBlank())
        assertNotNull(result.nextKey)
        val next = repository.searchNext(channelId, requireNotNull(result.nextKey))
        assertEquals(listOf("short-next"), next.videos.map { it.id })
        assertEquals("issued-next", requests[2]["continuation"]?.jsonPrimitive?.content)
        assertFalse(requests[2].containsKey("query"))
        assertFalse(requests[2].containsKey("browseId"))
        assertEquals(3, requests.size)
    }
}
