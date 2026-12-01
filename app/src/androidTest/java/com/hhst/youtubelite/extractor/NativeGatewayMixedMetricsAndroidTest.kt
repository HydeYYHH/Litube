@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.extractor
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.PreferenceStore
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.data.media.*
import com.hhst.youtubelite.diagnostics.DiagnosticContext
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.gallery.GalleryImages
import com.hhst.youtubelite.ui.about.AboutActivity
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.GlobalContext
import androidx.media3.datasource.DataSpec
import com.hhst.youtubelite.player.datasource.YoutubeHttpDataSource
import java.io.InputStream

/** Completes all native-only network gateways together, with real local sockets and decoders. */
class NativeGatewayMixedMetricsAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val id = "nativeAPI01"
    private val visitor = "native-api-visitor"

    @Test fun allNativeGatewaysHaveCompletePairedInputs() {
        val arguments = InstrumentationRegistry.getArguments()
        val warmupCount = arguments.getString("apiWarmups")?.toInt() ?: 1
        val sampleCount = arguments.getString("apiSamples")?.toInt() ?: 3
        require(warmupCount > 0 && sampleCount > 0)
        val preferences = PreferenceStore.app(app)
        val prefix = "youtube-session:config:"
        val saved = preferences.keys().filter { it.startsWith(prefix) }.associateWith(preferences::readString)
        val auth = MemoryAuthStore().apply { write(MediaSession.KEY_VISITOR, visitor) }
        MediaSession.initialize(auth)
        val readPool = MediaClient::class.java.getDeclaredField("readWorkers").apply { isAccessible = true }.get(null)
            as ThreadPoolExecutor
        InstrumentationRegistry.getArguments().getString("expectedReadWorkers")?.toInt()?.let {
            assertEquals("Installed native capacity must match its frozen variant", it, readPool.maximumPoolSize)
        }
        val writePool=MediaClient::class.java.getDeclaredField("writeWorkers").apply {isAccessible=true}.get(null)
            as ThreadPoolExecutor
        arguments.getString("expectedWriteWorkers")?.toInt()?.let {assertEquals(it,writePool.maximumPoolSize)}
        val records = JSONArray()
        val warmup = JSONArray()
        try {
            for (loadMs in listOf(0, 200)) for (entry in listOf("session.capture", "source.native", "source.full", "source.script", "thumbnail.await", "gallery.load", "updates.check", "media.range")) {
                repeat(warmupCount + sampleCount) { sample ->
                    preferences.keys().filter { it.startsWith(prefix) }.forEach(preferences::remove)
                    GatewayWire().use { wire ->
                        val calls = Calls()
                        val client = OkHttpClient.Builder().eventListenerFactory { calls.listener() }
                            .addInterceptor { chain ->
                                val request = chain.request()
                                val redirected = wire.url(request.url.encodedPath).toHttpUrlBuilder()
                                    .encodedQuery(request.url.encodedQuery).build()
                                chain.proceed(request.newBuilder().url(redirected).build())
                            }.build()
                        val load = if (loadMs > 0) wire.arm() else null
                        calls.firstRequest = { first -> load?.start(first + TimeUnit.MILLISECONDS.toNanos(loadMs.toLong())) }
                        val phases=ConcurrentLinkedQueue<JSONObject>()
                        val processCpuStarted=android.os.Process.getElapsedCpuTime()
                        val started = System.nanoTime()
                        var recorded:JSONObject?=null
                        try {
                            invoke(entry, wire, client, sample, phases)
                            val ended = System.nanoTime()
                            assertTrue("Every supported gateway sends a successful request", calls.rows.isNotEmpty())
                            assertTrue(calls.rows.all { it.optInt("status") in (if (entry == "media.range") listOf(206) else listOf(200)) && it.has("endNs") && !it.has("error") })
                            assertTrue("Every foreground exchange has actual request and response body observations",
                                calls.rows.all {it.has("requestBytes") && it.has("responseBytes")})
                            assertEquals("The independent server observes every foreground exchange",calls.rows.size,wire.foregroundCalls.get())
                            assertEquals("Actual request-body consumption agrees with the client",wire.foregroundRequestBytes.get(),calls.rows.sumOf{it.getLong("requestBytes")})
                            assertEquals("Actual encoded consumption agrees with independently encoded known server content",wire.foregroundExpectedEncodedResponseBytes.get(),calls.rows.sumOf{it.getLong("responseBytes")})
                            val sampleRecord = JSONObject().put("entry", entry)
                                .put("backgroundWriteCount",if(load==null)0 else 2)
                                .put("backgroundBarrierReadCount",load?.readsReached?.get() ?: 0)
                                .put("backgroundBarrierWriteCount",load?.writesReached?.get() ?: 0)
                                .put("writeWorkerLimit",writePool.maximumPoolSize)
                                .put("serverForegroundCalls",wire.foregroundCalls.get())
                                .put("serverConsumedRequestBytes",wire.foregroundRequestBytes.get())
                                .put("serverExpectedEncodedResponseBytes",wire.foregroundExpectedEncodedResponseBytes.get()).put("backgroundReadCount", if (load == null) 0 else 4)
                                .put("readWorkerLimit", readPool.maximumPoolSize).put("loadStartsAtFirstForegroundHttp", true)
                                .put("loadReleaseDeadlineNs", load?.end?.get() ?: 0L).put("readLoadMs", loadMs).put("sample", sample).put("durationMs", (ended - started) / 1e6)
                                .put("firstHttpDispatchMs", (calls.rows.minOf { it.getLong("startNs") } - started) / 1e6)
                                .put("processCpuMs",android.os.Process.getElapsedCpuTime()-processCpuStarted)
                                .put("phases",JSONArray(phases.toList()))
                                .put("requests", JSONArray(calls.rows.toList())).put("maximumForegroundHttp", calls.peak.get())
                            recorded=sampleRecord
                            if (sample < warmupCount) warmup.put(sampleRecord) else records.put(sampleRecord)
                        } finally {
                            try { load?.close();recorded?.put("completedBackgroundCalls",load?.completedCount ?: 0) } finally {
                                client.connectionPool.evictAll()
                                client.dispatcher.executorService.shutdown()
                            }
                        }
                    }
                }
            }
            assertEquals(8 * 2 * sampleCount, records.length())
        } finally {
            File(app.filesDir, "native-mixed-gateway-metrics.json").writeText(JSONObject()
                .put("scope", "Original eight native gateways; idle and verified four GET reads/two POST writes; independent server/client body counters")
                .put("warmupsPerEntry", warmupCount).put("samplesPerEntry", sampleCount)
                .put("samples", records).put("excludedWarmup", warmup).toString())
            MediaSession.initialize(PreferencesAuthStore(app)) {
                GlobalContext.get().get<ExtensionManager>().isEnabled(PreferenceKeys.PRIVATE_BROWSING)
            }
            preferences.keys().filter { it.startsWith(prefix) }.forEach(preferences::remove)
            saved.forEach { (key, value) -> if (value != null) preferences.putString(key, value) }
        }
    }

    private fun String.toHttpUrlBuilder() = toHttpUrl().newBuilder()

    private fun invoke(entry: String, wire: GatewayWire, client: OkHttpClient, sample: Int,
                       phases: ConcurrentLinkedQueue<JSONObject>) {
        fun mark(name: String) { phases.add(JSONObject().put("stage", name).put("atNs", System.nanoTime())) }
        when (entry) {
            "session.capture" -> {
                val sessions = YoutubeSessionProvider(app, client)
                val session = sessions.captureBounded(id, true, System.nanoTime() + TimeUnit.SECONDS.toNanos(10), { true })
                assertTrue(sessions.isCurrent(session)); assertEquals(visitor, session.visitorData)
            }
            "source.native", "source.full", "source.script" -> {
                val sessions = YoutubeSessionProvider(app, client)
                val diagnostics = ExtractionDiagnostics()
                val solver = object : SignatureSolver {
                    override fun signatureTimestamp(playerUrl: String, context: ExtractionContext) = 1
                    override fun solve(playerUrl: String, signatures: Set<String>, throttles: Set<String>, context: ExtractionContext) =
                        SignatureSolver.Solutions(emptyMap(), emptyMap())
                    override fun playerScript(playerUrl: String, context: ExtractionContext) = error("Direct formats require no solver")
                }
                val tokens = object : PoTokenMinter {
                    override fun mint(request: PoTokenMinter.TokenRequest, context: ExtractionContext): PoTokenMinter.Token = error("Direct formats require no token")
                    override fun invalidate(scope: String) {}
                    override fun invalidateAll() {}
                }
                val playback = MscPlayback(solver, tokens, identity = { RequestContext(visitor = visitor) })
                val host = YoutubeExtractionHost(sessions, client, solver, tokens, diagnostics,
                    YoutubeMediaRequests(sessions, diagnostics), BrowserPlayerResponses(sessions), AdaptiveClientOrder(), playback)
                mark("source-objects-ready")
                val fresh = entry == "source.full"
                val context = host.context(id, fresh, false, null, { true }, System.nanoTime() + TimeUnit.SECONDS.toNanos(10), true, DiagnosticContext(videoId = id))
                mark("source-context-ready")
                if (entry == "source.script") {
                    val answer = context.get("https://www.youtube.com/s/player/fixture/base.js", emptyMap())
                    assertEquals(200, answer.responseCode); assertTrue(answer.responseBody.contains("signatureTimestamp"))
                } else {
                    val result = host.resolve(id, context, null, fresh)
                    mark("source-resolved")
                    assertTrue(result.stream.formats.any { it.url.endsWith("/media.mp4") })
                }
            }
            "thumbnail.await" -> withClientDelegate(YoutubeThumbnail, client) {
                val image = runBlocking { YoutubeThumbnail.await("https://i.ytimg.com/image/${System.nanoTime()}-$sample.png", 64) }
                assertNotNull(image); assertEquals(64, image!!.width); assertEquals(Color.BLUE, image.getPixel(32, 32))
            }
            "gallery.load" -> withClientDelegate(GalleryImages, client) {
                val image = GalleryImages.load(app, "https://i.ytimg.com/image/${System.nanoTime()}.png")
                try { assertEquals("image/png", image.mime); assertEquals(Color.BLUE, image.bitmap.getPixel(32, 32)) }
                finally { image.bitmap.recycle(); assertTrue(image.file.delete()) }
            }
            "media.range" -> {
                val source = YoutubeHttpDataSource.Factory(client, "NativeApiFixture").createDataSource()
                val spec = DataSpec.Builder().setUri(wire.url("/media.bin"))
                    .setPosition(65_536).setLength(131_072).build()
                val bytes = ByteArrayOutputStream()
                try {
                    assertEquals(131_072L, source.open(spec))
                    val buffer = ByteArray(8192)
                    while (true) { val count = source.read(buffer, 0, buffer.size); if (count < 0) break; bytes.write(buffer, 0, count) }
                    assertArrayEquals(wire.mediaBytes.copyOfRange(65_536, 196_608), bytes.toByteArray())
                } finally { source.close() }
            }
            "updates.check" -> {
                val koin = GlobalContext.get()
                val original = koin.get<OkHttpClient>()
                koin.declare<OkHttpClient>(client, allowOverride = true)
                try {
                    wire.releaseTag = "v99.0.$sample"
                    mark("about-launch-start")
                    ActivityScenario.launch<AboutActivity>(Intent(app, AboutActivity::class.java)).use { scenario ->
                        lateinit var activity: AboutActivity
                        scenario.onActivity { activity=it }
                        mark("about-activity-ready")
                        val title=app.getString(R.string.about_check_update)
                        val label=awaitSemantics(activity) { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text==title }==true }
                        mark("about-action-ready")
                        instrumentation.runOnMainSync {
                            var button:SemanticsNode?=label
                            while(button!=null && button!!.config.getOrNull(SemanticsActions.OnClick)?.action==null) button=button!!.parent
                            assertTrue(requireNotNull(button).config[SemanticsActions.OnClick].action?.invoke()==true)
                        }
                        mark("about-action-dispatched")
                        awaitSemantics(activity) { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(wire.releaseTag) }==true }
                        mark("about-result-semantics")
                        // A real committed UI frame is required after the result; the observer does not wait for UiAutomation's implicit accessibility idle timeout.
                        val committed=CountDownLatch(1)
                        instrumentation.runOnMainSync {
                            activity.window.decorView.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                            activity.window.decorView.postInvalidateOnAnimation()
                        }
                        assertTrue(committed.await(10,TimeUnit.SECONDS))
                        mark("about-result-committed")
                    }
                    mark("about-activity-closed")
                } finally { koin.declare<OkHttpClient>(original, allowOverride = true); assertSame(original, koin.get<OkHttpClient>()) }
            }
        }
    }

    private fun withClientDelegate(owner: Any, client: OkHttpClient, work: () -> Unit) {
        val field = owner.javaClass.getDeclaredField("http\$delegate").apply { isAccessible = true }
        val old = field.get(null)
        try {
            field.set(null, lazyOf(client))
            assertSame(client, (field.get(null) as Lazy<*>).value)
            work()
        } finally { field.set(null, old); assertSame(old, field.get(null)) }
    }

    private fun awaitSemantics(activity:AboutActivity,predicate:(SemanticsNode)->Boolean):SemanticsNode {
        val deadline=SystemClock.uptimeMillis()+10_000
        while(SystemClock.uptimeMillis()<deadline) {
            var found:SemanticsNode?=null
            instrumentation.runOnMainSync { found=findSemantics(activity.window.decorView,predicate) }
            found?.let { return it }
            SystemClock.sleep(10)
        }
        error("Native gateway UI did not settle")
    }
    private fun findSemantics(view:View,predicate:(SemanticsNode)->Boolean):SemanticsNode? {
        fun match(node:SemanticsNode):SemanticsNode?=if(predicate(node))node else node.children.firstNotNullOfOrNull(::match)
        val owner=runCatching { view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner }.getOrNull()
        owner?.let { match(it.rootSemanticsNode) }?.let { return it }
        if(view is ViewGroup)for(index in 0 until view.childCount)findSemantics(view.getChildAt(index),predicate)?.let { return it }
        return null
    }

    private class Calls {
        @Volatile var firstRequest: ((Long) -> Unit)? = null
        private val firstSeen = AtomicBoolean()
        val rows = ConcurrentLinkedQueue<JSONObject>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        fun listener() = object : EventListener() {
            private val row = JSONObject()
            override fun callStart(call: Call) {
                if(call.request().body==null)row.put("requestBytes",0L)
                row.put("method", call.request().method).put("path", call.request().url.encodedPath).put("startNs", System.nanoTime())
                if (firstSeen.compareAndSet(false, true)) firstRequest?.invoke(row.getLong("startNs"))
                peak.accumulateAndGet(active.incrementAndGet(), ::maxOf); rows.add(row)
            }
            override fun requestBodyEnd(call:Call,byteCount:Long) {row.put("requestBytes",byteCount)}
            override fun responseHeadersEnd(call: Call, response: Response) { row.put("status", response.code);response.header("X-Fixture-Payload-SHA256")?.let { row.put("fixturePayloadSha256",it) } }
            override fun responseBodyEnd(call: Call, byteCount: Long) { row.put("responseBytes", byteCount) }
            override fun callEnd(call: Call) { row.put("endNs", System.nanoTime()); active.decrementAndGet() }
            override fun callFailed(call: Call, ioe: IOException) { row.put("endNs", System.nanoTime()).put("error", ioe.javaClass.name); active.decrementAndGet() }
        }
    }

    private inner class GatewayWire : NanoHTTPD("127.0.0.1", 0), AutoCloseable {
        override fun createClientHandler(socket: java.net.Socket, input: InputStream): ClientHandler {
            socket.tcpNoDelay = true
            return super.createClientHandler(socket, input)
        }
        val mediaBytes = ByteArray(262_144) { (it % 251).toByte() }
        private val png = ByteArrayOutputStream().also { output ->
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(Color.BLUE); bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); bitmap.recycle()
            }
        }.toByteArray()
        val foregroundCalls=AtomicInteger()
        val foregroundRequestBytes=AtomicLong()
        val foregroundExpectedEncodedResponseBytes=AtomicLong()
        private fun response(status:NanoHTTPD.Response.Status,mime:String,body:ByteArray,acceptEncoding:String):NanoHTTPD.Response {
            foregroundCalls.incrementAndGet();foregroundExpectedEncodedResponseBytes.addAndGet(expectedNanoEncodedBodyBytes(mime,body,acceptEncoding))
            return newFixedLengthResponse(status,mime,body.inputStream(),body.size.toLong())
        }
        @Volatile var releaseTag = "v99.0.0"
        @Volatile var load: Load? = null
        init { start() }
        fun url(path: String) = "http://127.0.0.1:$listeningPort$path"
        override fun serve(session: IHTTPSession): NanoHTTPD.Response {
            check(session.headers["transfer-encoding"]==null) {"Owned fixture requires a known finite request body"}
            var remaining=session.headers["content-length"]?.toInt() ?: 0
            check(remaining in 0..1_048_576)
            var consumed=0L;val buffer=ByteArray(8192)
            while(remaining>0) {
                val count=session.inputStream.read(buffer,0,minOf(buffer.size,remaining));check(count>0)
                consumed+=count;remaining-=count
            }
            if(session.uri!="/background")foregroundRequestBytes.addAndGet(consumed)
            if (session.uri == "/background") {
                val current = requireNotNull(load)
                when(session.method) {Method.GET -> current.readsReached.incrementAndGet();Method.POST -> {
                    check(consumed==2L);current.writesReached.incrementAndGet()
                };else -> error("Unexpected synthetic method")}
                current.ready.countDown()
                check(current.release.await(10, TimeUnit.SECONDS))
                var remaining = current.end.get() - System.nanoTime()
                while (remaining > 0) { TimeUnit.NANOSECONDS.sleep(remaining); remaining = current.end.get() - System.nanoTime() }
                return newFixedLengthResponse("{}")
            }
            if (session.uri == "/media.bin") {
                val range = requireNotNull(session.headers["range"]).removePrefix("bytes=").split('-')
                val start = range[0].toInt(); val last = range[1].toInt()
                val body = mediaBytes.copyOfRange(start, last + 1)
                return response(NanoHTTPD.Response.Status.PARTIAL_CONTENT, "application/octet-stream", body,session.headers["accept-encoding"].orEmpty()).apply {
                    addHeader("Content-Range", "bytes $start-$last/${mediaBytes.size}")
                    addHeader("Accept-Ranges", "bytes")
                }
            }
            if (session.uri.startsWith("/image/")) return response(NanoHTTPD.Response.Status.OK, "image/png", png,session.headers["accept-encoding"].orEmpty())
            val body = when {
                session.uri == "/watch" -> """<script>ytcfg.set({"LOGGED_IN":false,"VISITOR_DATA":"$visitor","INNERTUBE_CONTEXT":{"client":{"visitorData":"$visitor"}},"PLAYER_JS_URL":"/s/player/fixture/base.js"});</script>"""
                session.uri.contains("/s/player/") -> "var signatureTimestamp=1;"
                session.uri.endsWith("/releases/latest") -> """{"tag_name":"$releaseTag","draft":false,"prerelease":false}"""
                else -> """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$id","title":"Fixture","lengthSeconds":"20"},"streamingData":{"formats":[{"itag":18,"height":360,"width":640,"bitrate":300000,"mimeType":"video/mp4; codecs=\"avc1.42001e, mp4a.40.2\"","url":"https://www.youtube.com/media.mp4"}]}}"""
            }
            return response(NanoHTTPD.Response.Status.OK, "application/json", body.toByteArray(Charsets.UTF_8),session.headers["accept-encoding"].orEmpty()).apply {
                val rawDigest=java.security.MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8))
                addHeader("X-Fixture-Payload-SHA256",rawDigest.joinToString(""){"%02x".format(it)})
            }
        }
        fun arm(): Load = Load(this).also { load = it; it.arm() }
        override fun close() { stop() }
    }

    private inner class Load(private val wire: GatewayWire) : AutoCloseable {
        val ready = CountDownLatch(6)
        val readsReached=AtomicInteger()
        val writesReached=AtomicInteger()
        var completedCount=0;private set
        val release = CountDownLatch(1)
        val end = AtomicLong()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val http = OkHttpClient()
        private lateinit var jobs: List<Deferred<Unit>>
        fun arm() {
            val client = MediaClient(http)
            jobs = List(6) { index -> scope.async {
                val block:(RequestContext,HttpClient)->Unit={_,transport ->
                    check(transport.execute(HttpRequest(method=if(index<4)"GET" else "POST",url=wire.url("/background"),body=if(index<4)"" else "{}")).status==200)
                }
                if(index<4)client.read(block) else client.write(block)
            } }
            check(ready.await(10, TimeUnit.SECONDS)) {"Four actual reads and two complete POST bodies must reach the native barrier"}
            check(readsReached.get()==4 && writesReached.get()==2)
        }
        fun start(deadline: Long) {check(ready.count==0L && readsReached.get()==4 && writesReached.get()==2);end.set(deadline);release.countDown()}
        override fun close() {
            release.countDown()
            try { runBlocking { withTimeout(15_000) { jobs.awaitAll() } };completedCount=jobs.count{it.isCompleted && !it.isCancelled};check(completedCount==6) } finally {
                scope.cancel()
                http.connectionPool.evictAll()
                http.dispatcher.executorService.shutdown()
            }
        }
    }
}
