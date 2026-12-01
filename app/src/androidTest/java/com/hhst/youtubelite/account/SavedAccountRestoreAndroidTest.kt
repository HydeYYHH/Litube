package com.hhst.youtubelite.account

import androidx.test.core.app.ApplicationProvider
import com.hhst.youtubelite.App
import com.hhst.youtubelite.account.data.SavedAccountRestorer
import com.hhst.youtubelite.data.media.AccountRestoration
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.hhst.youtubelite.data.media.PreferencesAuthStore
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.GlobalContext

class SavedAccountRestoreAndroidTest {
    @Test fun theApplicationEntryRetriesTheSavedLoginWithoutOpeningTheBrowser() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<App>()
        val koin = GlobalContext.get()
        val previous = koin.get<SavedAccountRestorer>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val calls = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.incrementAndGet() == 1) throw SSLHandshakeException("Interrupted handshake")
            val body = """{"accountItem":{"accountId":"owner","isSelected":true}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody()).build()
        }.build()
        val store = MemoryAuthStore().apply {
            write(MediaSession.KEY_WEB_COOKIES, "SAPISID=fixture")
            write(MediaSession.KEY_ACCOUNT_INDEX, "1")
        }
        try {
            MediaSession.initialize(store)
            koin.declare(SavedAccountRestorer(http, scope), allowOverride = true)
            assertTrue(runCatching { app.restoreSavedSession().await() }.isFailure)
            assertFalse(MediaSession.signedIn())
            assertTrue((MediaSession.restoration.value as AccountRestoration.Failed).canRetry)
            assertNotNull(store.read(MediaSession.KEY_WEB_COOKIES))
            val restored = app.restoreSavedSession(retry = true).await()
            assertTrue(restored.signedIn)
            assertEquals(1, restored.webSession!!.accountIndex)
            assertEquals(restored, MediaSession.snapshot())
            assertEquals(AccountRestoration.Idle, MediaSession.restoration.value)
            assertEquals(3, calls.get())
        } finally {
            scope.cancel()
            koin.declare(previous, allowOverride = true)
            MediaSession.initialize(PreferencesAuthStore(app)) {
                koin.get<ExtensionManager>().isEnabled(PreferenceKeys.PRIVATE_BROWSING)
            }
        }
    }
}
