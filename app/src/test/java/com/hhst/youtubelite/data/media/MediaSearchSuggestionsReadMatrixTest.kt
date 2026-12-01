package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.SearchHistoryStore
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class MediaSearchSuggestionsReadMatrixTest {
    private class History : SearchHistoryStore {
        private val entriesByAccount = mutableMapOf<String, List<String>>()
        @Synchronized override fun read(account: String) = entriesByAccount[account].orEmpty()
        @Synchronized override fun write(account: String, entries: List<String>) { entriesByAccount[account] = entries }
    }

    @Test fun historyVideoAndMusicSuggestionsMergeWithOneVideoRequest() = runBlocking {
        val calls = AtomicInteger()
        val context = RequestContext()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("[\"jazz\",[\"jazz live\",\"jazz quartet\"]]".toResponseBody()).build()
        }.build()) { context }
        val source = MediaSearchSuggestions(client, History(), music = { listOf("jazz live", "jazz music") }, identity = { context })
        source.record("jazz quartet")
        val rows = source.rows("jazz")
        assertEquals(listOf("jazz quartet"), rows.history)
        assertEquals(listOf("jazz live", "jazz music"), rows.suggestions)
        assertEquals(1, calls.get())
        assertEquals(listOf("jazz quartet"), source.rows("").history)
        assertEquals(1, calls.get())
    }

    @Test fun anAccountChangeRetiresPendingSuggestionsAndItsHistory() = runBlocking {
        val owner = AtomicReference(RequestContext(accountId = "first", generation = 1))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            entered.complete(Unit)
            runBlocking { release.await() }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("[\"jazz\",[\"old account result\"]]".toResponseBody()).build()
        }.build(), owner::get)
        val source = MediaSearchSuggestions(client, History(), identity = owner::get)
        source.record("jazz first")
        val pending = async(Dispatchers.IO) { runCatching { source.rows("jazz") } }
        try {
            withTimeout(5_000) { entered.await() }
            owner.set(RequestContext(accountId = "second", generation = 2))
            release.complete(Unit)
            assertTrue(withTimeout(5_000) { pending.await() }.exceptionOrNull() is CancellationException)
            assertTrue(source.localRows("jazz").history.isEmpty())
        } finally { release.complete(Unit) }
    }
}
