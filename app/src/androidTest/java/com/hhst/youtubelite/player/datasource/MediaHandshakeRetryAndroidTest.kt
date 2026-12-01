@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player.datasource

import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.hhst.youtubelite.extractor.ExtractionDiagnostics
import com.hhst.youtubelite.extractor.MediaProtocol
import com.hhst.youtubelite.extractor.MediaRange
import com.hhst.youtubelite.extractor.MediaRequestPlan
import com.hhst.youtubelite.extractor.StreamClient
import com.hhst.youtubelite.extractor.WebAccount
import com.hhst.youtubelite.extractor.YoutubeMediaRequests
import com.hhst.youtubelite.extractor.YoutubeWebSession
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MediaHandshakeRetryAndroidTest {
    @Test fun aHandshakeEofRetriesTheSamePlanAndReadsRealSocketBytes() {
        Fixture().use { fixture ->
            fixture.server.enqueue(MockResponse().setBody("abcdefgh"))
            assertArrayEquals("abcdefgh".toByteArray(), fixture.read())
            assertEquals(2, fixture.requests.size)
            val first = fixture.requests[0]
            val second = fixture.requests[1]
            assertTrue(first === second)
            assertTrue(first.tag(MediaRequestPlan::class.java) === fixture.plan)
            assertEquals("bytes=0-7", first.header("Range"))
            assertEquals(1, fixture.server.requestCount)
        }
    }

    @Test fun aSecondHandshakeEofIsReturnedWithoutAThirdAttempt() {
        Fixture(failures = 2).use { fixture ->
            fixture.expectFailure { it.causes().any { cause -> cause is SSLHandshakeException } }
            assertEquals(2, fixture.requests.size)
            assertEquals(0, fixture.server.requestCount)
        }
    }

    @Test fun certificateFailureDoesNotRetryEvenWithAnEofInItsChain() {
        Fixture(failure = { handshake(EOFException().apply { initCause(CertificateException()) }) }).use { fixture ->
            fixture.expectFailure { it.causes().any { cause -> cause is CertificateException } }
            assertEquals(1, fixture.requests.size)
        }
    }

    @Test fun closingTheSourceAfterTheFailedHandshakePreventsAnotherCall() {
        Fixture().use { fixture ->
            fixture.beforeFailure = { fixture.source.close() }
            fixture.expectFailure { true }
            assertEquals(1, fixture.requests.size)
        }
    }

    @Test fun switchingIdentityAfterTheFailedHandshakePreventsAnotherCall() {
        Fixture().use { fixture ->
            fixture.beforeFailure = { fixture.current = false }
            fixture.expectFailure { it.causes().any { cause -> cause.message == "MEDIA_SESSION_CHANGED" } }
            assertEquals(1, fixture.requests.size)
        }
    }

    @Test fun anExpiredPlanCannotStartTheRetry() {
        Fixture(expiresAfterMs = 2_000).use { fixture ->
            fixture.beforeFailure = {
                val remaining = fixture.plan.expiresAtMillis - System.currentTimeMillis()
                if (remaining > 0) CountDownLatch(1).await(remaining + 10, TimeUnit.MILLISECONDS)
            }
            fixture.expectFailure { it.causes().any { cause -> cause.message == "MEDIA_URL_EXPIRED" } }
            assertEquals(1, fixture.requests.size)
        }
    }

    @Test fun theRetryUsesTheRemainingOpenBudget() {
        Fixture(openTimeoutMs = 1_000).use { fixture ->
            fixture.server.enqueue(MockResponse().setBody("abcdefgh").setHeadersDelay(1_500, TimeUnit.MILLISECONDS))
            fixture.beforeFailure = { CountDownLatch(1).await(400, TimeUnit.MILLISECONDS) }
            val started = System.nanoTime()
            fixture.expectFailure { it.causes().any { cause -> cause is SocketTimeoutException && cause.message == "MEDIA_OPEN_TIMEOUT" } }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("A retry must not receive a new open budget: ${elapsedMs}ms", elapsedMs < 1_300)
            assertEquals(2, fixture.requests.size)
        }
    }

    @Test fun anHttpRefusalAndABodyFailureDoNotReplayTheRequest() {
        Fixture(failures = 0).use { fixture ->
            fixture.server.enqueue(MockResponse().setResponseCode(403))
            fixture.expectFailure { true }
            assertEquals(1, fixture.requests.size)
        }
        Fixture(failures = 0, length = 131_072).use { fixture ->
            fixture.server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(131_072)))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            fixture.expectFailure { true }
            assertEquals(1, fixture.requests.size)
            assertEquals(1, fixture.server.requestCount)
        }
    }

    private class Fixture(
        private val failures: Int = 1,
        private val failure: () -> IOException = { handshake(EOFException()) },
        openTimeoutMs: Long = 6_000,
        expiresAfterMs: Long = 60_000,
        private val length: Int = 8,
    ) : Closeable {
        val server = MockWebServer().apply { start() }
        var current = true
        var beforeFailure: () -> Unit = {}
        private val session = YoutubeWebSession("handshake", WebAccount.ANONYMOUS, 0, null, null, null,
            "visitor", "fixture-UA", 0, null, "fixture", JsonObject(emptyMap())) { "" }
        val plan = MediaRequestPlan(session, StreamClient.VISIONOS, MediaProtocol.HTTPS, MediaRange.HEADER,
            resourceLength = length.toLong(), expiresAtMillis = System.currentTimeMillis() + expiresAfterMs)
        private val plans = YoutubeMediaRequests({ current }, ExtractionDiagnostics())
        private val http = OkHttpClient.Builder().addInterceptor(plans.interceptor()).build()
        val requests = mutableListOf<Request>()
        private val attempts = AtomicInteger()
        private val calls = object : Call.Factory {
            override fun newCall(request: Request): Call {
                requests += request
                val delegate = http.newCall(request)
                val attempt = attempts.incrementAndGet()
                return object : Call by delegate {
                    override fun execute(): Response {
                        if (attempt <= failures) {
                            beforeFailure()
                            throw failure()
                        }
                        return delegate.execute()
                    }
                }
            }
        }
        val source = YoutubeHttpDataSource.Factory(calls, "fixture-UA").setMediaRequests(plans, plan)
            .setOpenTimeoutMs(openTimeoutMs).createDataSource()
        fun read(): ByteArray {
            source.open(DataSpec.Builder().setUri(server.url("/videoplayback").toString()).setLength(length.toLong()).build())
            val result = ByteArray(length)
            var read = 0
            while (read < result.size) {
                val count = source.read(result, read, result.size - read)
                if (count == C.RESULT_END_OF_INPUT) break
                read += count
            }
            assertEquals(length, read)
            return result
        }
        fun expectFailure(predicate: (IOException) -> Boolean) {
            try { read(); fail("Expected a controlled transport failure") }
            catch (error: IOException) { assertTrue(error.javaClass.simpleName, predicate(error)) }
        }
        override fun close() {
            source.close()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
            server.shutdown()
        }
    }

    private companion object {
        fun handshake(cause: Throwable): SSLHandshakeException = SSLHandshakeException("Controlled handshake closure").apply { initCause(cause) }
        fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(16)
    }
}
