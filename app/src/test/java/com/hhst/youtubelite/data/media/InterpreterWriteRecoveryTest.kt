package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import java.net.Proxy
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

/** A lost public GET may recover; a delivered business POST remains one-shot. */
class InterpreterWriteRecoveryTest {
    private val script = "https://www.google.com/js/th/abcdefghijklmnop.js"
    private fun client(server: MockWebServer): MediaClient {
        val rewrite = Interceptor { chain ->
            chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
        }
        return MediaClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).addInterceptor(rewrite).build())
    }
    @Test fun publicInterpreterGetInWriteRecoversFromAReusedSocketFailure(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("warm"))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setBody("script"))
            val client = client(server)
            assertEquals("warm", client.read { _, http -> http.execute(HttpRequest("GET", script)).body })
            assertEquals("script", client.write { _, http -> http.execute(HttpRequest("GET", script)).body })
            assertEquals(3, server.requestCount)
            repeat(3) { assertEquals("GET", server.takeRequest().method) }
        }
    }
    @Test fun aPostToTheSameUrlIsNeverRetriedAfterTheServerReceivedIt(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("warm"))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setBody("must-not-be-used"))
            val client = client(server)
            assertEquals("warm", client.read { _, http -> http.execute(HttpRequest("GET", script)).body })
            assertTrue(runCatching { client.write { _, http -> http.execute(HttpRequest("POST", script, body = "{\"value\":true}")) } }
                .exceptionOrNull() is MediaException)
            assertEquals(2, server.requestCount)
            assertEquals("GET", server.takeRequest().method)
            assertEquals("POST", server.takeRequest().method)
        }
    }
}
