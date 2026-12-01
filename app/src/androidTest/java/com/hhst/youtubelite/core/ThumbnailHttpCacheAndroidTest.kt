package com.hhst.youtubelite.core

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Same binary drives the real thumbnail HTTP client and decoder on both APKs. */
class ThumbnailHttpCacheAndroidTest {
    @Test fun responseReuseKeepsPixelsAndReportsEndToEndImageTraffic() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val args=InstrumentationRegistry.getArguments()
        val run=requireNotNull(args.getString("evidenceRun")).also { require(it.matches(Regex("[A-Za-z0-9_-]+"))) }
        val expected=args.getString("expectedImageCache")=="true"
        val out=File(instrumentation.targetContext.filesDir,"thumbnail-cache/$run").apply { mkdirs() }
        val image=instrumentation.context.assets.open("performance/thumbnail-cache/image.jpg").use { it.readBytes() }
        fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val prefs=GlobalContext.get().get<ExtensionManager>()
        val oldPrivacy=prefs.isEnabled(PreferenceKeys.PRIVATE_BROWSING)
        fun privacy(value:Boolean)=instrumentation.runOnMainSync { prefs.setEnabled(PreferenceKeys.PRIVATE_BROWSING,value) }
        privacy(false);assertFalse(MediaSession.privateBrowsing())
        // Reflect only an existing private getter, so baseline has no reference to new symbols.
        val getter=YoutubeThumbnail.javaClass.getDeclaredMethod("getHttp").apply { isAccessible=true }
        val production=getter.invoke(YoutubeThumbnail) as OkHttpClient
        assertEquals(expected,production.cache!=null)
        val wire=AtomicLong();val calls=AtomicLong();val rows=JSONArray();val checks=JSONArray()
        var cacheControl="public, max-age=7200";var tag="v1";var latencyMs=0L;var complete=false
        val server=MockWebServer()
        server.dispatcher=object:Dispatcher() {
            override fun dispatch(request:RecordedRequest):MockResponse {
                if(request.getHeader("If-None-Match")==tag)return MockResponse().setResponseCode(304)
                    .setHeader("Cache-Control",cacheControl).setHeader("ETag",tag).setHeadersDelay(latencyMs,TimeUnit.MILLISECONDS)
                return MockResponse().setHeader("Content-Type","image/jpeg").setHeader("Cache-Control",cacheControl)
                    .setHeader("ETag",tag).setBody(Buffer().write(image)).setHeadersDelay(latencyMs,TimeUnit.MILLISECONDS)
            }
        }
        server.start()
        val client=production.newBuilder().addInterceptor { chain->
            val request=chain.request()
            chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
        }.addNetworkInterceptor { chain->
            calls.incrementAndGet()
            val response=chain.proceed(chain.request());val body=requireNotNull(response.body)
            val counted=object:ForwardingSource(body.source()) {
                override fun read(sink:Buffer,byteCount:Long):Long=super.read(sink,byteCount).also { if(it>0)wire.addAndGet(it) }
            }.buffer()
            response.newBuilder().body(object:ResponseBody() {
                override fun contentType()=body.contentType()
                override fun contentLength()=body.contentLength()
                override fun source()=counted
            }).build()
        }.build()
        val pixels=mutableMapOf<Int,String>()
        suspend fun load(path:String,dimension:Int=128,transport:OkHttpClient=client):Bitmap {
            val bitmap=requireNotNull(YoutubeThumbnail.load("https://i.ytimg.com/$path",dimension,YoutubeThumbnail.version.value,transport))
            val pixelValues=IntArray(bitmap.width*bitmap.height);bitmap.getPixels(pixelValues,0,bitmap.width,0,0,bitmap.width,bitmap.height)
            val bytes=ByteBuffer.allocate(pixelValues.size*4).apply { asIntBuffer().put(pixelValues) }.array()
            val hash=sha(bytes)
            pixels[dimension]?.let { assertEquals("Identical encoded image must decode to identical pixels",it,hash) }?:run { pixels[dimension]=hash }
            assertEquals(dimension.coerceAtMost(480),maxOf(bitmap.width,bitmap.height))
            return bitmap
        }
        fun clearHttp() { production.cache?.let {
            YoutubeThumbnail.javaClass.getDeclaredMethod("clearNetworkCache").invoke(YoutubeThumbnail)
            assertEquals(0L,it.size())
        } }
        fun check(name:String,start:Long,expectedCalls:Long) {
            assertEquals(name,expectedCalls,calls.get()-start)
            checks.put(JSONObject().put("case",name).put("passed",true).put("networkRequests",calls.get()-start))
        }
        try {
            clearHttp();var start=calls.get();load("fresh-$run");load("fresh-$run",480)
            check("fresh resize reuses encoded response",start,if(expected)1 else 2)
            cacheControl="no-store";start=calls.get();load("nostore-$run");load("nostore-$run")
            check("server no-store",start,2);cacheControl="public, max-age=7200"
            privacy(true);assertTrue(MediaSession.privateBrowsing());start=calls.get()
            load("fresh-$run");load("fresh-$run");check("private reads bypass storage",start,2)
            privacy(false);assertFalse(MediaSession.privateBrowsing())
            clearHttp();load("validate-$run")
            val validate=client.newBuilder().addInterceptor { chain->chain.proceed(chain.request().newBuilder()
                .cacheControl(CacheControl.Builder().maxAge(0,TimeUnit.SECONDS).build()).build()) }.build()
            start=calls.get();var before=wire.get();load("validate-$run",transport=validate)
            check("conditional validation",start,1);assertEquals(if(expected)0L else image.size.toLong(),wire.get()-before)
            tag="v2";start=calls.get();before=wire.get();load("validate-$run",transport=validate)
            check("changed validator",start,1);assertEquals(image.size.toLong(),wire.get()-before)
            clearHttp();start=calls.get();load("validate-$run");check("explicit cache clear",start,1)
            for(delay in listOf(0L,80L,250L)) {
                latencyMs=delay
                for(phase in listOf("cold","repeat","validated"))for(sample in 0 until 12) {
                    clearHttp();YoutubeThumbnail.clearMemory()
                    val path="$run-$delay-$phase-$sample.jpg";val dimension=if(sample%2==0)128 else 480
                    if(phase!="cold")load(path,dimension)
                    val requestClient=if(phase=="validated")validate else client
                    start=calls.get();before=wire.get();val at=System.nanoTime()
                    val decoded=load(path,dimension,requestClient);val elapsed=(System.nanoTime()-at)/1e6
                    val count=calls.get()-start;val bytes=wire.get()-before
                    assertEquals(if(expected&&phase=="repeat")0L else 1L,count)
                    assertEquals(if(expected&&phase!="cold")0L else image.size.toLong(),bytes)
                    rows.put(JSONObject().put("latencyMs",delay).put("phase",phase).put("sample",sample)
                        .put("warmup",sample<5).put("durationMs",elapsed).put("networkRequests",count).put("networkBodyBytes",bytes)
                        .put("dimension",dimension).put("width",decoded.width).put("height",decoded.height).put("pixelSha256",pixels.getValue(dimension)))
                    File(out,"partial.json").writeText(JSONObject().put("rows",rows).toString())
                }
            }
            complete=true
        } finally {
            privacy(oldPrivacy);clearHttp();YoutubeThumbnail.clearMemory();server.shutdown()
            File(out,"result.json").writeText(JSONObject().put("complete",complete).put("expectedImageCache",expected)
                .put("rows",rows).put("protocolChecks",checks).put("imageSha256",sha(image)).put("imageBytes",image.size)
                .put("actualThumbnailClientAndDecoder",true).put("wholeApplicationTrafficCovered",false)
                .put("whole139Accepted",false).put("televisionContacted",false).toString())
        }
    }
}
