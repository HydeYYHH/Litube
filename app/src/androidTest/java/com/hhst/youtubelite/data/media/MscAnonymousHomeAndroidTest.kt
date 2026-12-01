package com.hhst.youtubelite.data.media

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.home.domain.FeedItem
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.transportError
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class MscAnonymousHomeAndroidTest {
    @Test fun productionHomePreparesAndInstallsTheVisitorBeforeReadingNativeRecommendations() = runBlocking<Unit>(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("mscAnonymousHome") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fresh = arguments.getString("freshAnonymousHome") == "1"
        if (fresh) MediaSession.initialize(MemoryAuthStore())
        try {
            captureProductionHome(fresh)
        } finally {
            if (fresh) MediaSession.initialize(PreferencesAuthStore(context))
        }
    }

    private suspend fun captureProductionHome(fresh: Boolean) {
        val initial = MediaSession.snapshot()
        assumeTrue("This probe requires the app's anonymous mode", !initial.signedIn)
        val initiallyVerified = MediaSession.anonymousHomeIdentityVerified(initial)
        val documents = AtomicInteger()
        val browses = AtomicInteger()
        val exchanges = CopyOnWriteArrayList<JSONObject>()
        val report = JSONObject().put("timeUtc", Instant.now().toString()).put("accountReads", false)
            .put("freshAnonymousHome", fresh).put("initialVisitorVerified", initiallyVerified)
        var failure: Throwable? = null
        var result: JSONObject? = null
        // Preserve the production client's pool, DNS, TLS, proxy, listeners and timeouts.
        val base = GlobalContext.get().get<OkHttpClient>()
        val observed = base.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val stage = when {
                request.url.host == "www.youtube.com" && request.url.isHttps &&
                    request.method == "GET" && request.url.encodedPath == "/" -> {
                    documents.incrementAndGet()
                    "prepareVisitor"
                }
                request.url.host == "www.youtube.com" && request.url.isHttps &&
                    request.method == "POST" && request.url.encodedPath == "/youtubei/v1/browse" -> {
                    browses.incrementAndGet()
                    "home"
                }
                else -> error("unexpected_home_endpoint")
            }
            check(request.header("Authorization") == null && request.header("X-Goog-PageId") == null &&
                request.header("X-Goog-AuthUser") == null) { "anonymous_request_has_account_headers" }
            val exchange = JSONObject().put("stage", stage)
            if (stage == "home") {
                val visitorVerified = MediaSession.anonymousHomeIdentityVerified(MediaSession.snapshot())
                exchange.put("visitorVerifiedBeforeBrowse", visitorVerified)
                check(visitorVerified) { "home_started_before_visitor_installation" }
            }
            try {
                chain.proceed(request).also { response ->
                    exchange.put("status", response.code)
                    exchanges += exchange
                }
            } catch (error: Exception) {
                exchange.put("failure", safeFailure(error))
                exchanges += exchange
                throw error
            }
        }.build()
        val home = MediaHomeRepository(MediaClient(observed, MediaSession::freshContext))
        try {
            val page = withTimeout(150_000) { home.loadHome("All") }
            result = JSONObject().put("items", page.items.size)
                .put("videos", page.items.count { it is FeedItem.Video })
                .put("shortsRails", page.items.count { it is FeedItem.Shorts })
                .put("messages", page.messages.size).put("hasContinuation", page.nextKey != null)
            assertFalse(MediaSession.snapshot().signedIn)
            assertTrue(MediaSession.anonymousHomeIdentityVerified(MediaSession.snapshot()))
            assertNull("Home must retain the native response rather than a discovery fallback", page.catalog)
            assertTrue("The real native Home endpoint must be read", browses.get() >= 1)
            if (!initiallyVerified) {
                assertTrue("A fresh visitor must come from the WEB document", documents.get() in 1..2)
                assertTrue(MediaSession.snapshot().generation > initial.generation)
                assertEquals("prepareVisitor", exchanges.first().getString("stage"))
            }
        } catch (error: Throwable) {
            failure = error
        } finally {
            val current = MediaSession.snapshot()
            val installed = !current.signedIn && MediaSession.anonymousHomeIdentityVerified(current)
            val stages = JSONArray()
                .put(JSONObject().put("stage", "prepareVisitor").put("attempts", documents.get())
                    .put("outcome", when {
                        initiallyVerified -> "not_required"
                        installed -> "complete"
                        browses.get() == 0 && failure != null -> "failed"
                        else -> "incomplete"
                    }).apply { if (!installed && browses.get() == 0 && failure != null) put("failure", safeFailure(failure!!)) })
                .put(JSONObject().put("stage", "installVisitor").put("outcome", when {
                    initiallyVerified -> "not_required"
                    installed && current.generation > initial.generation -> "complete"
                    else -> "blocked"
                }).put("visitorVerified", installed).put("generationAdvanced", current.generation > initial.generation))
                .put(JSONObject().put("stage", "home").put("attempts", browses.get())
                    .put("outcome", if (result != null && failure == null) "complete" else if (browses.get() == 0) "blocked" else "failed")
                    .apply {
                        result?.let { put("result", it) }
                        if (failure != null && browses.get() > 0) put("failure", safeFailure(failure!!))
                    })
            report.put("stages", stages).put("exchanges", JSONArray(exchanges))
            DeviceEvidence.writeJson(if (fresh) "msc-anonymous-home-fresh.json" else "msc-anonymous-home.json", report.toString(2))
        }
        failure?.let { throw it }
    }

    private fun safeFailure(error: Throwable): JSONObject {
        val failure: RequestError? = when (error) {
            is RequestException -> error.failure
            is Exception -> transportError(error)
            else -> null
        }
        val causeClass = failure?.cause?.substringBefore(':')
            ?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_.\\$]{0,159}")) }
            ?: error.javaClass.simpleName
        return JSONObject().put("kind", failure?.kind?.name ?: "ASSERTION")
            .put("code", failure?.code ?: "home_assertion_failed").put("causeClass", causeClass)
    }
}
