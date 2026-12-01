package com.hhst.youtubelite.account

import com.hhst.youtubelite.account.data.MediaSignInService
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class MediaSignInServiceTest {
    @Test fun aNewBrowserLoginCanReplaceAnInvalidStoredSessionWithoutRefreshingIt() = runBlocking {
        val store = MemoryAuthStore().apply {
            write(MediaSession.KEY_WEB_COOKIES, "SAPISID=expired")
            write(MediaSession.KEY_ACCOUNT_INDEX, "0")
        }
        MediaSession.initialize(store)
        try {
            var requests = 0
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                requests++
                assertEquals("/youtubei/v1/account/accounts_list", chain.request().url.encodedPath)
                assertEquals("SAPISID=new", chain.request().header("Cookie"))
                assertEquals("1", chain.request().header("X-Goog-AuthUser"))
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"accountItem":{"accountId":"second","isSelected":true}}"""
                        .toResponseBody("application/json".toMediaType())).build()
            }.build()
            assertEquals("second", MediaSignInService(http).complete(WebSession("SAPISID=new", 1)).single().id)
            assertEquals(2, requests)
            assertEquals("SAPISID=new", store.read(MediaSession.KEY_WEB_COOKIES))
        } finally { MediaSession.initialize(MemoryAuthStore()) }
    }
}
