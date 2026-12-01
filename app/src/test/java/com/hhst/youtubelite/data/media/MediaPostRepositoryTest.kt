package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.post.domain.PostIdentity
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaPostRepositoryTest {
    private val channelId = "UC_x5XG1OV2P6uZZ5FSM9Ttw"
    private val landing = """{"metadata":{"channelMetadataRenderer":{"externalId":"$channelId","title":"Author"}},
        "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"title":"Publicaciones","tabIdentifier":"posts",
        "endpoint":{"commandMetadata":{"webCommandMetadata":{"url":"/channel/$channelId/posts"}},
        "browseEndpoint":{"browseId":"$channelId","params":"posts-tab"}}}}]}}}"""
    private fun row(id: String, next: String? = null) = """{"contents":[{"backstagePostRenderer":{"postId":"$id","contentText":{"simpleText":"Post $id"}}}
        ${next?.let { ",{\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\"$it\"}}}}" }.orEmpty()}]}"""

    private class Harness(val reply: (Request, String) -> String) {
        val account = AccountSession(RequestContext(webSession = WebSession("SAPISID=fixture"), generation = 7))
        val calls = mutableListOf<Pair<Request, String>>()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            calls += request to body
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(reply(request, body).toResponseBody()).build()
        }.build(), account::snapshot)
    }

    @Test fun signedInChannelPostsResolveHandlesAndAppendThroughTheProductionChannelRepository() = runBlocking {
        val h = Harness { request, body -> when {
            request.url.encodedPath.endsWith("resolve_url") -> """{"browseEndpoint":{"browseId":"$channelId"}}"""
            body.contains("\"continuation\":\"page-2\"") -> row("Ugkx_second")
            body.contains("posts-tab") -> row("Ugkx_first", "page-2")
            else -> landing
        } }
        val repository = MediaChannelRepository(h.client, MediaPostRepository(h.client) { h.account }) { h.account }
        val first = repository.posts("@author")
        assertEquals(PostIdentity(channelId, "Ugkx_first"), first.posts.single().identity)
        assertNotEquals("page-2", first.nextKey)
        val next = repository.postsNext("@author", first.nextKey!!)
        assertEquals(PostIdentity(channelId, "Ugkx_second"), next.posts.single().identity)
        assertNull(next.nextKey)
        assertEquals(4, h.calls.size)
        h.calls.forEach { (request, body) ->
            assertTrue(body.contains("\"clientName\":\"WEB\""))
            assertTrue(request.header("Authorization")!!.startsWith("SAPISIDHASH "))
        }
    }

    @Test fun aPostLinkLoadsItsActualAuthorWithoutRequiringTheChannelInTheLink() = runBlocking {
        val h = Harness { _, _ -> """<script>var ytInitialData = {"backstagePostRenderer":{"postId":"Ugkx_post",
            "authorEndpoint":{"browseEndpoint":{"browseId":"UCauthor"}},"contentText":{"simpleText":"Hello"}}};</script>""" }
        val post = MediaPostRepository(h.client) { h.account }.post(PostIdentity("", "Ugkx_post"))!!
        assertEquals(PostIdentity("UCauthor", "Ugkx_post"), post.identity)
        assertEquals("Hello", post.text)
        assertEquals("GET", h.calls.single().first.method)
    }
}
