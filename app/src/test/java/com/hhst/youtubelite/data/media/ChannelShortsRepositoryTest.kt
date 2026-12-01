package com.hhst.youtubelite.data.media

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.Assert

class ChannelShortsRepositoryTest {
    @Test fun authenticatedChannelFollowsTheReturnedShortsCommandAndContinuation() = runBlocking {
        val requests = mutableListOf<String>()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val body = Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
            requests += Regex("\"(?:continuation|params)\"\\s*:\\s*\"([^\"]+)\"")
                .find(body)?.groupValues?.get(1) ?: "root"
            val answer = if (requests.size == 1) navigation else if (body.contains("\"continuation\"")) catalogContinuationFixture(shortPage) else shortPage
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(answer.toResponseBody()).build()
        }.build(), { catalogAccountContext() })
        val repository = MediaChannelRepository(client, MediaPostRepository(client), session = CatalogTestSession { catalogAccountContext() })
        val page = repository.shorts("UC_x5XG1OV2P6uZZ5FSM9Ttw")
        assertEquals(listOf("video123456"), page.shorts.map { it.id })
        assertEquals("Short title", page.shorts.single().title)
        Assert.assertNotEquals("next-shorts", page.nextKey)
        Assert.assertNotNull(page.nextKey)
        repository.shortsNext("UC_x5XG1OV2P6uZZ5FSM9Ttw", requireNotNull(page.nextKey))
        assertEquals(listOf("root", "shorts-command", "next-shorts"), requests)
    }

    private val navigation = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
        {"tabRenderer":{"tabIdentifier":"home","selected":true,"content":{"richGridRenderer":{"contents":[]}}}},
        {"tabRenderer":{"tabIdentifier":"shorts","title":"Shorts","endpoint":{"browseEndpoint":{
            "browseId":"UC_x5XG1OV2P6uZZ5FSM9Ttw","params":"shorts-command"}}}}
    ]}}}"""
    private val shortPage = """{"contents":{"items":[{"tileRenderer":{"header":{"tileHeaderRenderer":{"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/video123456/frame0.jpg"}]},"thumbnailOverlays":[{"tileMetadataRenderer":{"title":{"simpleText":"Short title"}}}]}},"onSelectCommand":{"reelWatchEndpoint":{"videoId":"video123456"}}}}],"continuations":[{"nextContinuationData":{"continuation":"next-shorts"}}]}}"""
}
