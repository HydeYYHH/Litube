package com.hhst.youtubelite.core

import com.hhst.youtubelite.diagnostics.DiagnosticNetwork
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Address
import okhttp3.Authenticator
import okhttp3.Cache
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailHttpClientTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun completeTlsAddressAndPoolIdentityMatchTheSharedClient() {
        val shared = OkHttpClient.Builder().build()
        Cache(temporary.newFolder(), 1024 * 1024).use { cache ->
            val image = thumbnailHttpClient(shared, cache)
            assertSame(shared.connectionPool, image.connectionPool)
            assertSame(shared.dispatcher, image.dispatcher)
            assertSame(shared.dns, image.dns)
            assertSame(shared.socketFactory, image.socketFactory)
            assertSame(shared.sslSocketFactory, image.sslSocketFactory)
            assertSame(shared.x509TrustManager, image.x509TrustManager)
            assertSame(shared.proxyAuthenticator, image.proxyAuthenticator)
            assertSame(shared.proxySelector, image.proxySelector)
            assertSame(shared.hostnameVerifier, image.hostnameVerifier)
            assertEquals(address(shared), address(image))
            val legacy = OkHttpClient.Builder().connectionPool(shared.connectionPool)
                .dispatcher(shared.dispatcher).dns(shared.dns).build()
            assertNotSame(shared.sslSocketFactory, legacy.sslSocketFactory)
            assertNotEquals(address(shared), address(legacy))
        }
    }

    @Test fun thumbnailCacheTimeoutsAndRedirectPolicyRemainIndependent() {
        Cache(temporary.newFolder(), 1024 * 1024).use { rootCache ->
            Cache(temporary.newFolder(), 1024 * 1024).use { thumbnailCache ->
                val shared = OkHttpClient.Builder().cache(rootCache)
                    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS).followRedirects(true).followSslRedirects(true).build()
                val image = thumbnailHttpClient(shared, thumbnailCache)
                assertSame(thumbnailCache, image.cache)
                assertNotSame(shared.cache, image.cache)
                assertEquals(5_000, image.connectTimeoutMillis)
                assertEquals(5_000, image.readTimeoutMillis)
                assertEquals(10_000, image.writeTimeoutMillis)
                assertEquals(10_000, image.callTimeoutMillis)
                assertFalse(image.followRedirects)
                assertFalse(image.followSslRedirects)
            }
        }
    }

    @Test fun apiCookiesAuthenticationAndCompressionInterceptorsAreNotInherited() {
        val apiCalls = AtomicInteger()
        val networkCalls = AtomicInteger()
        val originAuthCalls = AtomicInteger()
        val inheritedEvents = AtomicInteger()
        val shared = DiagnosticNetwork.install(OkHttpClient.Builder())
            .cookieJar(object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {}
                override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder()
                    .name("account").value("private").hostOnlyDomain(url.host).build())
            })
            .authenticator { _, response ->
                originAuthCalls.incrementAndGet()
                response.request.newBuilder().header("Authorization", "account").build()
            }
            .addInterceptor { chain ->
                apiCalls.incrementAndGet()
                chain.proceed(chain.request().newBuilder().header("Authorization", "account")
                    .header("Accept-Encoding", "br").build())
            }
            .addNetworkInterceptor { chain ->
                networkCalls.incrementAndGet()
                chain.proceed(chain.request().newBuilder().header("X-Api-State", "account").build())
            }
            .eventListenerFactory { inheritedEvents.incrementAndGet(); EventListener.NONE }
            .build()
        val server = MockWebServer()
        try {
            server.enqueue(MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "Basic realm=\"image\"").setBody("denied"))
            Cache(temporary.newFolder(), 1024 * 1024).use { cache ->
                val image = thumbnailHttpClient(shared, cache)
                assertEquals(1, image.interceptors.size)
                assertTrue(image.networkInterceptors.isEmpty())
                assertSame(Authenticator.NONE, image.authenticator)
                assertSame(CookieJar.NO_COOKIES, image.cookieJar)
                image.newCall(Request.Builder().url(server.url("/image")).build()).execute().use {
                    assertEquals(401, it.code)
                    assertEquals("denied", it.body!!.string())
                }
                val request = server.takeRequest(3, TimeUnit.SECONDS)!!
                assertNull(request.getHeader("Cookie"))
                assertNull(request.getHeader("Authorization"))
                assertNull(request.getHeader("X-Api-State"))
                assertNotEquals("br", request.getHeader("Accept-Encoding"))
                assertEquals(1, server.requestCount)
                assertEquals(0, apiCalls.get())
                assertEquals(0, networkCalls.get())
                assertEquals(0, originAuthCalls.get())
                assertEquals(0, inheritedEvents.get())
            }
        } finally { server.shutdown() }
    }

    @Test fun aSharedCleartextConnectionCanBeReusedAcrossClients() {
        val server = MockWebServer()
        val shared = OkHttpClient()
        try {
            server.enqueue(MockResponse().setBody("warm"))
            server.enqueue(MockResponse().setBody("image"))
            shared.newCall(Request.Builder().url(server.url("/warm")).build()).execute().use { it.body!!.string() }
            Cache(temporary.newFolder(), 1024 * 1024).use { cache ->
                thumbnailHttpClient(shared, cache).newCall(Request.Builder().url(server.url("/image")).build())
                    .execute().use { assertEquals("image", it.body!!.string()) }
            }
            assertEquals(0, server.takeRequest(3, TimeUnit.SECONDS)!!.sequenceNumber)
            assertEquals(1, server.takeRequest(3, TimeUnit.SECONDS)!!.sequenceNumber)
        } finally { shared.connectionPool.evictAll(); server.shutdown() }
    }

    @Test fun noSharedClientStillGetsOneDiagnosticWrapperAndTheImagePolicy() {
        Cache(temporary.newFolder(), 1024 * 1024).use { cache ->
            val image = thumbnailHttpClient(null, cache)
            assertEquals(1, image.interceptors.size)
            assertTrue(image.networkInterceptors.isEmpty())
            assertSame(CookieJar.NO_COOKIES, image.cookieJar)
            assertFalse(image.followRedirects)
            assertEquals(10_000, image.callTimeoutMillis)
        }
    }

    private fun address(client: OkHttpClient) = Address("i.ytimg.com", 443, client.dns,
        client.socketFactory, client.sslSocketFactory, client.hostnameVerifier, client.certificatePinner,
        client.proxyAuthenticator, client.proxy, client.protocols, client.connectionSpecs, client.proxySelector)
}
