package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.net.SocketException
import kotlinx.coroutines.CancellationException

class MediaHistoryRecoveryTest {
    @Test fun switchingAccountsDuringPauseDoesNotAskTheNewAccountToSignIn() = runBlocking {
        val identity = AtomicReference(RequestContext(accountId = "primary",
            webSession = WebSession("SAPISID=fixture"), generation = 7))
        val writes = AtomicInteger()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.encodedPath.endsWith("/browse")) state(false) else {
                writes.incrementAndGet()
                identity.set(identity.get().copy(generation = 8))
                """{"feedbackResponses":[{"isProcessed":true}]}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("test").body(body.toResponseBody()).build()
        }.build(), identity::get)

        val failure = runCatching { MediaLibraryRepository(client).setHistoryPaused(true) }.exceptionOrNull()

        assertTrue("Retired account actions must cancel", failure is CancellationException)
        assertEquals(1, writes.get())
    }

    private fun state(paused: Boolean?) = if (paused == null) "{}" else
        """{"secondaryContents":{"browseFeedActionsRenderer":{"contents":[{"buttonRenderer":{
            "icon":{"iconType":"${if (paused) "PLAY_OUTLINED" else "PAUSE_OUTLINED"}"},
            "navigationEndpoint":{"confirmDialogEndpoint":{"content":{"confirmDialogRenderer":{
                "confirmEndpoint":{"feedbackEndpoint":{"feedbackToken":"history-control",
                    "actions":[{"localWatchHistoryCommand":{"localWatchHistoryCommandType":
                        "LOCAL_WATCH_HISTORY_COMMAND_TYPE_${if (paused) "RESUME" else "PAUSE"}"}}]}}}}}}}
        }]}}}"""

    @Test fun aPausedStateCanSettleWithoutRepeatingTheManagementWrite() = runBlocking {
        val writes = AtomicInteger()
        val reads = AtomicInteger()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.encodedPath.endsWith("/browse")) {
                state(reads.incrementAndGet() >= 3)
            } else { writes.incrementAndGet(); throw SocketException("connection reset") }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test").body(body.toResponseBody()).build()
        }.build()) { RequestContext(accountId = "primary", webSession = WebSession("SAPISID=access"), generation = 7) }
        MediaLibraryRepository(client).setHistoryPaused(true)
        assertEquals(1, writes.get())
        assertEquals(3, reads.get())
    }

    @Test fun knownOldPauseStateAllowsOneBoundedIdempotentRetry() = runBlocking {
        val writes = AtomicInteger()
        val reads = AtomicInteger()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.encodedPath.endsWith("/browse")) {
                reads.incrementAndGet(); state(false)
            } else if (writes.incrementAndGet() == 1) throw SocketException("connection reset") else """{"feedbackResponses":[{"isProcessed":true}]}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test").body(body.toResponseBody()).build()
        }.build()) { RequestContext(accountId = "primary", webSession = WebSession("SAPISID=access"), generation = 7) }
        MediaLibraryRepository(client).setHistoryPaused(true)
        assertEquals(2, writes.get())
        assertEquals(4, reads.get())
    }

    @Test fun missingManagementStateIsNotInferredFromAnEmptyHistory() = runBlocking {
        val writes = AtomicInteger()
        val reads = AtomicInteger()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.encodedPath.endsWith("/browse")) {
                if (reads.incrementAndGet() == 1) state(false) else """{"contents":[]}"""
            } else { writes.incrementAndGet(); throw SocketException("connection reset") }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test").body(body.toResponseBody()).build()
        }.build()) { RequestContext(accountId = "primary", webSession = WebSession("SAPISID=access"), generation = 7) }
        assertTrue(runCatching { MediaLibraryRepository(client).setHistoryPaused(true) }.exceptionOrNull() is UnconfirmedActionException)
        assertEquals(1, writes.get())
        assertEquals(3, reads.get())
    }
}
