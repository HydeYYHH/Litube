package com.hhst.youtubelite.account

import com.hhst.youtubelite.account.data.SavedAccountRestorer
import com.hhst.youtubelite.data.media.AccountRestoration
import com.hhst.youtubelite.data.media.MediaException
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SavedAccountRestorerTest {
    private lateinit var store: MemoryAuthStore
    private lateinit var scope: CoroutineScope

    @Before fun setup() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = MemoryAuthStore()
        store.write(MediaSession.KEY_WEB_COOKIES, "SAPISID=fixture")
        store.write(MediaSession.KEY_ACCOUNT_INDEX, "1")
        store.write(MediaSession.KEY_ACCOUNT_ID, "brand")
        MediaSession.initialize(store)
    }

    @After fun cleanup() {
        scope.cancel()
        MediaSession.initialize(MemoryAuthStore())
    }

    @Test fun theSharedStartupAndAccountPageRestorerRecoversWithoutAnotherLogin() = runBlocking {
        val calls = AtomicInteger()
        val restorer = restorer { request ->
            if (calls.incrementAndGet() == 1) throw SSLHandshakeException("Handshake interrupted")
            response(request)
        }
        val before = MediaSession.snapshot()
        assertEquals(AccountRestoration.Pending, MediaSession.restoration.value)
        val failure = runCatching { restorer.restore().await() }.exceptionOrNull() as MediaException
        assertEquals(RequestFailure.TRANSPORT, failure.failure.kind)
        val unavailable = MediaSession.restoration.value as AccountRestoration.Failed
        assertTrue(unavailable.canRetry)
        assertFalse(MediaSession.signedIn())
        assertNotNull(store.read(MediaSession.KEY_WEB_COOKIES))
        repeat(10) { MediaSession.snapshot(); MediaSession.freshContext() }
        restorer.restore().await()
        assertEquals(1, calls.get())

        val restored = restorer.restore(retry = true).await()
        assertTrue(restored.signedIn)
        assertTrue(restored.generation > before.generation)
        assertEquals("brand", restored.onBehalfOfUser)
        assertEquals(1, restored.webSession!!.accountIndex)
        assertEquals(restored, MediaSession.snapshot())
        assertEquals(AccountRestoration.Idle, MediaSession.restoration.value)
        assertEquals(3, calls.get())
        restorer.restore(retry = true).await()
        assertEquals(3, calls.get())
    }

    @Test fun anAuthenticationRejectionRequiresSignInAndIsNotRetriedAsANetworkFailure() = runBlocking {
        val calls = AtomicInteger()
        val restorer = restorer { request -> calls.incrementAndGet(); response(request, 401) }
        val error = runCatching { restorer.restore().await() }.exceptionOrNull() as MediaException
        assertEquals(RequestFailure.AUTH, error.failure.kind)
        assertFalse((MediaSession.restoration.value as AccountRestoration.Failed).canRetry)
        repeat(3) { restorer.restore(retry = true).await() }
        assertEquals(1, calls.get())
        assertNotNull(store.read(MediaSession.KEY_WEB_COOKIES))
        assertFalse(MediaSession.signedIn())
    }

    @Test fun serverLimitAndChallengeFailuresKeepSavedCredentialsAvailableForExplicitRetry() = runBlocking {
        for ((status, expected) in listOf(429 to RequestFailure.HTTP, 503 to RequestFailure.HTTP, 302 to RequestFailure.VERIFICATION)) {
            MediaSession.initialize(store)
            val calls = AtomicInteger()
            val restorer = restorer { request ->
                if (calls.incrementAndGet() == 1) response(request, status) else response(request)
            }
            val error = runCatching { restorer.restore().await() }.exceptionOrNull() as MediaException
            assertEquals(expected, error.failure.kind)
            assertTrue((MediaSession.restoration.value as AccountRestoration.Failed).canRetry)
            assertNotNull(store.read(MediaSession.KEY_WEB_COOKIES))
            assertTrue(restorer.restore(retry = true).await().signedIn)
            assertEquals(3, calls.get())
        }
    }

    @Test fun concurrentStartupAndAccountPageRetriesShareInstallationAndWaiterCancellation() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val restorer = restorer { request ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            response(request)
        }
        val owner = restorer.restore()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(AccountRestoration.Running, MediaSession.restoration.value)
            repeat(10) { assertSame(owner, restorer.restore(retry = true)) }
            val waiting = launch { owner.await() }
            waiting.cancelAndJoin()
            assertFalse(owner.isCancelled)
            release.countDown()
            assertTrue(owner.await().signedIn)
            assertEquals(2, calls.get())
        } finally {
            release.countDown()
        }
    }

    @Test fun signingOutDuringRestoreCannotReinstallCredentialsOrPublishARetryFailure() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val restorer = restorer { request ->
            calls.incrementAndGet()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            response(request)
        }
        val restoring = restorer.restore()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            MediaSession.signOut()
            val signedOut = MediaSession.snapshot()
            release.countDown()
            assertTrue(runCatching { restoring.await() }.isFailure)
            assertEquals(signedOut, MediaSession.snapshot())
            assertFalse(MediaSession.signedIn())
            assertTrue(MediaSession.accounts().isEmpty())
            assertNull(store.read(MediaSession.KEY_WEB_COOKIES))
            assertEquals(AccountRestoration.Idle, MediaSession.restoration.value)
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
        }
    }

    private fun restorer(execute: (Request) -> Response) = SavedAccountRestorer(
        OkHttpClient.Builder().addInterceptor { chain -> execute(chain.request()) }.build(), scope)

    private fun response(request: Request, status: Int = 200): Response {
        val brand = request.header("X-Goog-PageId") == "brand"
        val profiles = """{"items":[
            {"accountItem":{"accountId":"owner","isSelected":${!brand}}},
            {"accountItem":{"accountId":"brand","isSelected":$brand,"pageIdToken":{"pageId":"brand"}}}]}"""
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
            .apply {
                if (status == 429) header("Retry-After", "1")
                if (status == 302) header("Location", "https://www.google.com/sorry/index")
            }.body((if (status == 200) profiles else "{}").toResponseBody()).build()
    }
}
