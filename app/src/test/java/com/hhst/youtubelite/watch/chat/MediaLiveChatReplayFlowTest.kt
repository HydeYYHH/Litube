package com.hhst.youtubelite.watch.chat

import androidx.lifecycle.viewModelScope

import com.hhst.youtubelite.data.media.MediaClient
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class MediaLiveChatReplayFlowTest {
    @Before fun setup() { Dispatchers.setMain(Dispatchers.Unconfined) }
    @After fun cleanup() { Dispatchers.resetMain() }

    @Test fun seekingBackThroughTheNativeReplayClearsFutureMessagesFromTheViewModel() = runBlocking {
        val account = AccountSession()
        val position = AtomicLong(10_000)
        val requests = CopyOnWriteArrayList<String>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            requests += body
            val earlier = body.contains("\"playerOffsetMs\":\"1000\"")
            val id = if (earlier) "earlier" else "future"
            val offset = if (earlier) 1_000 else 10_000
            val page = """{"continuationContents":{"liveChatContinuation":{"actions":[
                {"replayChatItemAction":{"videoOffsetTimeMsec":"$offset","actions":[
                  {"addChatItemAction":{"item":{"liveChatTextMessageRenderer":{"id":"$id","message":{"simpleText":"$id"}}}}}
                ]}}],"continuations":[{"liveChatReplayContinuationData":{"continuation":"next"}}]}}}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(page.toResponseBody()).build()
        }.build()
        val model = LiveChatViewModel(MediaLiveChatGateway(MediaClient(transport, account::snapshot)) { account })
        try {
            model.openReplay("initial", position::get)
            withTimeout(5_000) {
                model.uiState.first { (it.content as? LiveChatContent.Ready)?.messages?.any { it.id == "future" } == true }
            }
            position.set(1_000)
            val earlier = withTimeout(5_000) {
                model.uiState.first { (it.content as? LiveChatContent.Ready)?.messages?.any { it.id == "earlier" } == true }
            }
            assertEquals(listOf("earlier"), (earlier.content as LiveChatContent.Ready).messages.map { it.id })
            assertFalse(earlier.canSend)
            assertEquals(2, requests.size)
            requests.forEach { body -> assertTrue(body.contains("\"continuation\":\"initial\"")) }
        } finally {
            model.close()
            model.viewModelScope.cancel()
        }
    }
}
