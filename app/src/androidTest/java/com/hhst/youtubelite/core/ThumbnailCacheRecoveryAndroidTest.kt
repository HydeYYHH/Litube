package com.hhst.youtubelite.core

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

/** Failure responses must not gain a longer lifetime than the existing image miss policy. */
class ThumbnailCacheRecoveryAndroidTest {
    @Test fun malformedBodyDoesNotPoisonTheNextActualImageRead() = exercise(200)
    @Test fun missingResponseDoesNotPoisonTheNextActualImageRead() = exercise(404)

    private fun exercise(firstStatus:Int) = runBlocking {
        val bytes=InstrumentationRegistry.getInstrumentation().context.assets
            .open("performance/thumbnail-cache/image.jpg").use { it.readBytes() }
        val getter=YoutubeThumbnail.javaClass.getDeclaredMethod("getHttp").apply { isAccessible=true }
        val production=getter.invoke(YoutubeThumbnail) as OkHttpClient
        val cache=requireNotNull(production.cache)
        val broken=AtomicInteger();val unrelated=AtomicInteger();val server=MockWebServer()
        server.dispatcher=object:Dispatcher() {
            override fun dispatch(request:RecordedRequest):MockResponse {
                val first=if(request.path=="/broken")broken.incrementAndGet()==1 else { unrelated.incrementAndGet();false }
                return MockResponse().setResponseCode(if(first)firstStatus else 200)
                    .setHeader("Content-Type","image/jpeg").setHeader("Cache-Control","public, max-age=7200")
                    .setHeader("ETag",if(first)"invalid" else "valid")
                    .setBody(Buffer().write(if(first)byteArrayOf(1,2,3) else bytes))
            }
        }
        cache.evictAll();YoutubeThumbnail.clearMemory();server.start()
        val client=production.newBuilder().addInterceptor { chain->
            chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
        }.build()
        suspend fun load(path:String)=YoutubeThumbnail.load("https://i.ytimg.com/$path",128,YoutubeThumbnail.version.value,client)
        try {
            assertNotNull(load("unrelated"));assertEquals(1,unrelated.get())
            assertNull(load("broken"));assertEquals("Do not retry an invalid image immediately",1,broken.get())
            // Wait for the HTTP callback and response/cache writer to finish before testing the next read.
            val closedBy=SystemClock.elapsedRealtime()+10_000
            while(client.dispatcher.runningCallsCount()>0&&SystemClock.elapsedRealtime()<closedBy)Thread.sleep(5)
            assertEquals("The failed HTTP response must already be closed",0,client.dispatcher.runningCallsCount())
            YoutubeThumbnail.clearMemory()
            val restored=load("broken")
            assertNotNull("An unsuccessful image must not stay in the fresh HTTP cache",restored)
            assertEquals(2,broken.get())
            assertEquals(128,maxOf(restored!!.width,restored.height))
            assertNotNull(load("unrelated"))
            assertEquals("Reject only the failed URL; keep unrelated successful cached responses",1,unrelated.get())
        } finally { cache.evictAll();YoutubeThumbnail.clearMemory();server.shutdown() }
    }
}
