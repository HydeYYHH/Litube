package com.hhst.youtubelite.watch.chat

import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaLiveChatGatewayTest {
    @Test fun theReplayConvenienceEntryDeliversTheTerminalPageOnce() = runBlocking {
        val paths = mutableListOf<String>()
        val fixture = Fixture { request ->
            paths += request.url.encodedPath.substringAfterLast('/')
            200 to """{"continuationContents":{"liveChatContinuation":{"actions":[]}}}"""
        }
        var pages = 0
        withTimeout(5_000) { fixture.gateway.replay("replay", { 0L }) { pages++ } }
        assertEquals(1, pages)
        assertEquals(listOf("get_live_chat_replay"), paths)
    }

    private class Fixture(val respond: (Request) -> Pair<Int, String>) {
        val account = AccountSession(RequestContext(accountId = "owner", webSession = WebSession("SAPISID=test"), generation = 1))
        val gateway = MediaLiveChatGateway(MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val (status, body) = respond(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("test")
                .body(body.toResponseBody()).build()
        }.build(), account::snapshot)) { account }
    }
    private val page = """{"continuationContents":{"liveChatContinuation":{"actions":[],
        "continuations":[{"timedContinuationData":{"continuation":"next","timeoutMs":60000}}],
        "inputPanel":{"sendLiveChatMessageEndpoint":{"params":"server-params"}}}}}"""

    private suspend fun withReading(gateway: MediaLiveChatGateway, block: suspend () -> Unit) = coroutineScope {
        val ready = CompletableDeferred<Unit>()
        val listening = launch { gateway.listen("chat") { ready.complete(Unit) } }
        try { withTimeout(5_000) { ready.await() }; block() } finally { listening.cancelAndJoin() }
    }

    @Test fun sendingRequiresAnActiveReadAndCannotUseUnissuedParameters() = runBlocking {
        val fixture = Fixture { error("No request before reading") }
        assertTrue(runCatching { fixture.gateway.send("chat", "params", "hello") }.exceptionOrNull() is UnconfirmedActionException)
    }

    @Test fun anEligibleChatUsesTheSameAccountAndServerParamsWithoutAnExtraRead() = runBlocking {
        val paths = mutableListOf<String>()
        val fixture = Fixture { request ->
            val path = request.url.encodedPath.substringAfterLast('/')
            paths += path
            assertTrue(request.header("Authorization")!!.startsWith("SAPISIDHASH "))
            assertEquals("SAPISID=test", request.header("Cookie"))
            if (path == "get_live_chat") 200 to page
            else {
                val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                assertTrue(body.contains("\"params\":\"server-params\""))
                200 to """{"actions":[{"addChatItemAction":{"item":{"liveChatTextMessageRenderer":{"id":"server-id","message":{"simpleText":"hello"}}}}}]}"""
            }
        }
        withReading(fixture.gateway) { fixture.gateway.send("chat", "fallback", "hello") }
        assertEquals(listOf("get_live_chat", "send_message"), paths)
        assertTrue(runCatching { fixture.gateway.send("chat", "fallback", "hello") }.isFailure)
        assertEquals(2, paths.size)
    }

    @Test fun subscribersOnlyModePreventsTheWrite() = runBlocking {
        val paths = mutableListOf<String>()
        val fixture = Fixture { request ->
            paths += request.url.encodedPath.substringAfterLast('/')
            200 to page.replace("\"actions\":[]", "\"actions\":[],\"actionPanel\":{\"liveChatRestrictedParticipationRenderer\":{\"message\":{\"simpleText\":\"Subscribers-only mode\"}}}")
        }
        withReading(fixture.gateway) {
            val error = runCatching { fixture.gateway.send("chat", "params", "hello") }.exceptionOrNull()
            assertTrue(error is ChatPostingRestrictedException)
            assertEquals("Subscribers-only mode", (error as ChatPostingRestrictedException).reason)
        }
        assertEquals(listOf("get_live_chat"), paths)
    }

    @Test fun accountSwitchInvalidatesTheSenderWithoutWritingOrFallingBack() = runBlocking {
        var requests = 0
        val fixture = Fixture { requests++; 200 to page }
        withReading(fixture.gateway) {
            fixture.account.invalidate()
            assertTrue(runCatching { fixture.gateway.send("chat", "params", "hello") }.exceptionOrNull() is CancellationException)
        }
        assertEquals(1, requests)
    }

    @Test fun expiredSessionRequestsTheMainWebLoginAndNeverRetriesTheMessage() = runBlocking {
        val paths = mutableListOf<String>()
        val fixture = Fixture { request ->
            val path = request.url.encodedPath.substringAfterLast('/')
            paths += path
            if (path == "get_live_chat") 200 to page else 401 to "{}"
        }
        withReading(fixture.gateway) {
            assertTrue(runCatching { fixture.gateway.send("chat", "params", "hello") }.exceptionOrNull() is ChatAuthorizationRequiredException)
        }
        assertTrue(fixture.account.snapshot().signedIn)
        assertEquals(listOf("get_live_chat", "send_message"), paths)
    }
}
