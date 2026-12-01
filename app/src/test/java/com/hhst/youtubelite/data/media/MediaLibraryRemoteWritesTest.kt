package com.hhst.youtubelite.data.media

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaLibraryRemoteWritesTest {
    @Test fun removingRemoteHistorySendsItsOwnedFeedbackExactlyOnce() = runBlocking<Unit> {
        MediaSession.initialize(MemoryAuthStore())
        try {
            val context = signInTestAccount()
            val sent = mutableListOf<Pair<String, String>>()
            val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                sent += request.url.encodedPath to Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body("""{"feedbackResponses":[{"isProcessed":true}]}""".toResponseBody()).build()
            }.build()) { context }

            assertNull(MediaLibraryRepository(client).removeFromHistory("owned-history-removal"))

            assertEquals(1, sent.size)
            assertTrue(sent.single().first.endsWith("/feedback"))
            assertTrue(sent.single().second.contains("owned-history-removal"))
        } finally { MediaSession.initialize(MemoryAuthStore()) }
    }

    @Test fun clearingRemoteHistoryReadsAndUsesTheActualManagementCapability() = runBlocking<Unit> {
        MediaSession.initialize(MemoryAuthStore())
        try {
            val context = signInTestAccount()
            val sent = mutableListOf<Pair<String, String>>()
            val management = """{"secondaryContents":{"browseFeedActionsRenderer":{"contents":[{"buttonRenderer":{
                "icon":{"iconType":"DELETE"},"navigationEndpoint":{"confirmDialogEndpoint":{"content":{
                "confirmDialogRenderer":{"confirmEndpoint":{"feedbackEndpoint":{"feedbackToken":"owned-history-clear",
                "actions":[{"localWatchHistoryCommand":{"localWatchHistoryCommandType":"LOCAL_WATCH_HISTORY_COMMAND_TYPE_CLEAR"}}]}}}}}}
            }}]}}}"""
            val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                sent += request.url.encodedPath to body
                val reply = if (request.url.encodedPath.endsWith("/browse")) management
                    else """{"feedbackResponses":[{"isProcessed":true}]}"""
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body(reply.toResponseBody()).build()
            }.build()) { context }

            MediaLibraryRepository(client).clearHistory()

            assertEquals(2, sent.size)
            assertTrue(sent.first().first.endsWith("/browse"))
            assertTrue(sent.first().second.contains("FEhistory"))
            assertTrue(sent.last().first.endsWith("/feedback"))
            assertTrue(sent.last().second.contains("owned-history-clear"))
        } finally { MediaSession.initialize(MemoryAuthStore()) }
    }
}
