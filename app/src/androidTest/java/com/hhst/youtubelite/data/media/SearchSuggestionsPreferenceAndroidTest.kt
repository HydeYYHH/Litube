package com.hhst.youtubelite.data.media

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.PreferenceStore
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestionsPreferenceAndroidTest {
    @Test fun disablingOnlineSuggestionsKeepsHistoryAndMakesNoRequest() = runBlocking<Unit> {
        val store = PreferenceStore.of(InstrumentationRegistry.getInstrumentation().targetContext, "suggestion-preference-test")
        store.clearAll()
        val enabled = AtomicBoolean(false)
        val calls = AtomicInteger()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("[\"rose\",[\"rose live\"]]".toResponseBody()).build()
        }.build())
        val source = MediaSearchSuggestions(client, store, identity = { RequestContext() }, onlineEnabled = enabled::get)
        try {
            source.record("rose music")
            assertEquals(listOf("rose music"), source.rows("rose").history)
            assertTrue(source.rows("rose").suggestions.isEmpty())
            assertEquals(0, calls.get())
            enabled.set(true)
            assertEquals(listOf("rose live"), source.rows("rose").suggestions)
            assertEquals(1, calls.get())
        } finally { store.clearAll() }
    }

    @Test fun aResponseStartedBeforeDisablingCannotRestoreRemoteRows() = runBlocking<Unit> {
        val store = PreferenceStore.of(InstrumentationRegistry.getInstrumentation().targetContext, "suggestion-pending-test")
        store.clearAll()
        val enabled = AtomicBoolean(true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            entered.complete(Unit)
            runBlocking { release.await() }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("[\"rose\",[\"rose live\"]]".toResponseBody()).build()
        }.build())
        val source = MediaSearchSuggestions(client, store, identity = { RequestContext() }, onlineEnabled = enabled::get)
        try {
            source.record("rose music")
            val pending = async(Dispatchers.IO) { source.rows("rose") }
            withTimeout(5_000) { entered.await() }
            enabled.set(false)
            release.complete(Unit)
            val rows = withTimeout(5_000) { pending.await() }
            assertEquals(listOf("rose music"), rows.history)
            assertTrue(rows.suggestions.isEmpty())
        } finally { release.complete(Unit); store.clearAll() }
    }
}
