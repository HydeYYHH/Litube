package com.hhst.youtubelite.account

import com.hhst.youtubelite.account.data.MediaSignInService
import com.hhst.youtubelite.data.media.MediaException
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SignInServiceTest {
    private lateinit var store: MemoryAuthStore
    @Before fun setup() { store = MemoryAuthStore(); MediaSession.initialize(store) }
    @After fun cleanup() { MediaSession.initialize(MemoryAuthStore()) }

    private fun service(failProfiles: Boolean = false, beforeProfiles: () -> Unit = {}): MediaSignInService {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/youtubei/v1/account/accounts_list", request.url.encodedPath)
            assertTrue(request.header("Authorization")!!.startsWith("SAPISIDHASH "))
            assertEquals("SAPISID=fixture", request.header("Cookie"))
            beforeProfiles()
            val body = if (failProfiles) "{}" else """{"accountItem":{"accountId":"owner",
                "accountName":{"simpleText":"Owner"},"isSelected":true}}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (failProfiles) 503 else 200).message("test")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return MediaSignInService(http)
    }

    @Test fun failedIdentityDiscoveryDoesNotInstallOrPersistCookies() = runBlocking {
        try { service(true).complete(WebSession("SAPISID=fixture")); fail("Accepted an unverifiable login") }
        catch (_: MediaException) {
            assertFalse(MediaSession.signedIn())
            assertNull(store.read(MediaSession.KEY_WEB_COOKIES))
        }
    }

    @Test fun bothIdentityRequestsFinishBeforeTheAccountIsPublished() = runBlocking {
        var calls = 0
        val service = service(beforeProfiles = { calls++; assertFalse(MediaSession.signedIn()) })
        assertEquals("owner", service.complete(WebSession("SAPISID=fixture")).single().id)
        assertEquals(2, calls)
        assertEquals("owner", MediaSession.snapshot().accountId)
        assertTrue(MediaSession.signedIn())
    }

    @Test fun signingOutDuringDiscoveryCannotRestoreTheAccount() = runBlocking {
        val result = runCatching { service(beforeProfiles = MediaSession::signOut).complete(WebSession("SAPISID=fixture")) }
        assertTrue(result.isFailure)
        assertFalse(MediaSession.signedIn())
        assertNull(store.read(MediaSession.KEY_WEB_COOKIES))
    }
}
