package com.hhst.youtubelite.data.media

import androidx.test.platform.app.InstrumentationRegistry
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import java.io.File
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

/** Actual app DI transport and MediaClient; both APKs run the exact same test binary. */
class ResponseCompressionAndroidTest {
    @Test fun frozenReadAndWriteBodiesPreserveTheProtocolAndReportActualTraffic() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val args=InstrumentationRegistry.getArguments()
        val run=requireNotNull(args.getString("evidenceRun"));require(run.matches(Regex("[A-Za-z0-9_-]+")))
        val expected=args.getString("expectedBrotli")=="true"
        val output=File(instrumentation.targetContext.filesDir,"response-compression/$run").apply { mkdirs() }
        val assets=instrumentation.context.assets
        fun asset(name:String)=assets.open("performance/response-compression/$name").use { it.readBytes() }
        val manifest=JSONObject(String(asset("corpus.json")))
        val descriptions=manifest.getJSONArray("rows")
        val descriptionsByName=(0 until descriptions.length()).associate {
            val row=descriptions.getJSONObject(it);row.getString("fixture") to row
        }
        val encoded=descriptionsByName.keys.flatMap { name->listOf("gzip","br").map { codec->"$name.$codec" to asset("$name.$codec") } }.toMap()+
            mapOf("browse.identity" to asset("browse.identity"))
        val bodyBytes=AtomicLong();val networkRequests=AtomicLong()
        val rows=JSONArray();val protocol=JSONArray();var limited=false;var complete=false
        val server=MockWebServer()
        server.dispatcher=object:Dispatcher() {
            override fun dispatch(request:RecordedRequest):MockResponse {
                val name=request.path!!.substringBefore('?').trim('/')
                val codec=when {
                    request.method=="HEAD" || request.getHeader("Range")!=null || request.path!!.contains("range=")->"identity"
                    request.getHeader("Accept-Encoding")?.split(',')?.any { it.trim()=="br" }==true->"br"
                    request.getHeader("Accept-Encoding")?.contains("gzip")==true->"gzip"
                    else->"identity"
                }
                val bytes=if(request.method=="HEAD") byteArrayOf() else requireNotNull(encoded["$name.$codec"])
                return MockResponse().setHeader("Content-Type","application/json").setBody(Buffer().write(bytes)).apply {
                    if(codec!="identity")setHeader("Content-Encoding",codec)
                    if(limited)throttleBody(4096,32,TimeUnit.MILLISECONDS)
                }
            }
        }
        server.start()
        // The production compression interceptor precedes this test-only local URL rewrite.
        val transport=GlobalContext.get().get<OkHttpClient>().newBuilder()
            .addInterceptor { chain->
                val original=chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath+
                    (original.url.encodedQuery?.let { "?$it" }?:""))).build())
            }
            .addNetworkInterceptor { chain->
                networkRequests.incrementAndGet()
                val response=chain.proceed(chain.request());val body=requireNotNull(response.body)
                val source=object:ForwardingSource(body.source()) {
                    override fun read(sink:Buffer,byteCount:Long):Long=super.read(sink,byteCount).also { if(it>0)bodyBytes.addAndGet(it) }
                }.buffer()
                response.newBuilder().body(object:ResponseBody() {
                    override fun contentType()=body.contentType()
                    override fun contentLength()=body.contentLength()
                    override fun source()=source
                }).build()
            }.build()
        val client=MediaClient(transport)
        fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        fun request(name:String,url:String="https://www.youtube.com/$name",method:String="GET",headers:Map<String,String> = emptyMap(),payload:String=""):Pair<Double,RecordedRequest> {
            val started=System.nanoTime()
            val reply=runBlocking {
                val req=HttpRequest(method,url,headers,payload)
                if(method=="POST")client.write { _,http->http.execute(req) }
                else client.read { _,http->http.execute(req) }
            }
            val elapsed=(System.nanoTime()-started)/1e6
            assertEquals(200,reply.status)
            val bytes=reply.body.toByteArray(Charsets.UTF_8)
            if(method=="HEAD")assertEquals(0,bytes.size)
            else assertEquals(descriptionsByName.getValue(name).getString("decodedSha256"),sha(bytes))
            val sent=requireNotNull(server.takeRequest(2,TimeUnit.SECONDS))
            if(method=="POST") {
                assertEquals(payload,sent.body.readUtf8())
                assertEquals("fixture-only",sent.getHeader("Authorization"))
            }
            return elapsed to sent
        }
        try {
            val (postMs,post)=request("browse",method="POST",headers=mapOf("Authorization" to "fixture-only","Content-Type" to "application/json"),payload="{\"fixtureMutationOnly\":true}")
            assertEquals(if(expected)"br,gzip" else "gzip",post.getHeader("Accept-Encoding"))
            protocol.put(JSONObject().put("case","local-write-body-and-codec").put("passed",true).put("durationMs",postMs))
            for((url,headers) in listOf("https://www.youtube.com/browse" to mapOf("Range" to "bytes=0-100"),
                    "https://www.youtube.com/browse?range=0-100" to emptyMap(),
                    "https://www.youtube.com/browse" to mapOf("Accept-Encoding" to "identity"))) {
                val (_,sent)=request("browse",url=url,headers=headers)
                assertFalse(sent.getHeader("Accept-Encoding")?.contains("br")==true)
                protocol.put(JSONObject().put("case","explicit-range-or-encoding").put("passed",true))
            }
            val (_,head)=request("browse",method="HEAD")
            assertFalse(head.getHeader("Accept-Encoding")?.contains("br")==true)
            protocol.put(JSONObject().put("case","head-body-and-encoding").put("passed",true))
            for(throttled in listOf(false,true)) {
                limited=throttled
                for(name in listOf("browse","bootstrap","script")) {
                    for(sample in 0 until 12) {
                        val beforeBytes=bodyBytes.get();val beforeRequests=networkRequests.get()
                        val (elapsed,sent)=request(name)
                        val actualEncoding=sent.getHeader("Accept-Encoding")
                        assertEquals(if(expected)"br,gzip" else "gzip",actualEncoding)
                        val expectedBytes=descriptionsByName.getValue(name).getJSONObject("bytes").getLong(if(expected)"br" else "gzip")
                        assertEquals(expectedBytes,bodyBytes.get()-beforeBytes)
                        assertEquals(1L,networkRequests.get()-beforeRequests)
                        rows.put(JSONObject().put("load",if(throttled)"128KiBps" else "unthrottled")
                            .put("fixture",name).put("sample",sample).put("warmup",sample<5).put("durationMs",elapsed)
                            .put("networkBodyBytes",bodyBytes.get()-beforeBytes).put("requestsStarted",networkRequests.get()-beforeRequests)
                            .put("acceptEncoding",actualEncoding).put("decodedSha256",descriptionsByName.getValue(name).getString("decodedSha256")))
                        File(output,"partial.json").writeText(JSONObject().put("rows",rows).toString())
                    }
                }
            }
            complete=true
        } finally {
            server.shutdown()
            File(output,"result.json").writeText(JSONObject().put("complete",complete).put("evidenceRun",run)
                .put("expectedBrotli",expected).put("rows",rows).put("protocolChecks",protocol)
                .put("productionDiAndMediaClient",true).put("realOnlineWrites",false).put("receiverContacted",false)
                .put("wholeApiCoverage",false).put("playbackFirstSoundOrFrameCovered",false)
                .put("scope","Actual Android codec, raw body bytes, core read/write transport and frozen text bodies. Local URL rewrite after production interceptor; not whole139 or full playback.").toString())
        }
    }
}
