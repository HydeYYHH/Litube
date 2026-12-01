@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.cast
import android.graphics.Bitmap.CompressFormat.PNG
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy as ReflectProxy
import java.net.Proxy
import java.util.Locale.ROOT
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

import android.graphics.Color
import android.os.SystemClock
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extractor.*
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.player.datasource.MediaSourceResolver
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import com.hhst.youtubelite.player.engine.MemoryJsonCache
import com.hhst.youtubelite.player.engine.PlaybackEngine
import com.hhst.youtubelite.player.engine.streamCache
import com.hhst.youtubelite.player.sponsor.SponsorBlockManager
import com.yinnho.upnpcast.DLNACast
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Own guest SOAP receiver + separate actual Media3 decoder. No SSDP or physical receiver access. */
class DlnaHlsPlaybackAndroidTest {
    @get:Rule val activity = ActivityScenarioRule(ComponentActivity::class.java)
    private lateinit var receiver:ExoPlayer
    private lateinit var surface:SurfaceView
    private lateinit var engine:PlaybackEngine
    private lateinit var local:ExoPlayer
    private lateinit var model:PlayerViewModel
    private lateinit var cast:CastController
    private lateinit var dlna:DlnaController
    @Test fun advertisedHlsActuallyDecodes720pAndAudioAndKeepsSeekAndQuality() = exercise(true)
    @Test fun progressiveOnlyReceiverKeepsItsCompatibilityWithoutHls() = exercise(false)

    private fun exercise(dash: Boolean) {
        val instrumentation=InstrumentationRegistry.getInstrumentation();val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("dlnaLab")=="1")
        check(ContentSource.fixtures) { "Keep startup repositories isolated; never discover real receivers" }
        var base=""
        val guest="10.0.2.15"
        check(NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.any { it.hostAddress==guest })
        val app=instrumentation.targetContext;val http=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val media=listOf("video-360.mp4","video-720.mp4","audio.mp4","muxed-360.mp4").associateWith { name ->
            instrumentation.context.assets.open("cast/dlna-adaptive/$name").use { it.readBytes() }
        }
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO);val controlScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val store=ViewModelStore();val server=MockWebServer();val sourceUrl=AtomicReference("")
        val actions=java.util.Collections.synchronizedList(mutableListOf<String>())
        val stages=mutableListOf<Map<String,Any?>>()
        val run=requireNotNull(args.getString("evidenceRun")).also { require(it.matches(Regex("[A-Za-z0-9_-]+"))) }
        val out=File(app.filesDir,"dlna-hls/$run/${if(dash) "hls" else "legacy"}").apply { mkdirs() }
        val frameEpoch=AtomicInteger()
        val epochBeforeLoad=AtomicInteger()
        val renderedPts=AtomicLong(-1)
        var complete=false
        fun main(block:()->Unit)=instrumentation.runOnMainSync(block)
        fun await(label:String,timeout:Long=25_000,condition:()->Boolean) {
            val until=SystemClock.elapsedRealtime()+timeout
            while(true) { var ready=false;main { ready=condition() };if(ready)return
                check(SystemClock.elapsedRealtime()<until) { "Timed out $label; receiver=${receiver.playerError}; engine=${engine.snapshot.value}; dlna=${dlna.state.value}" }
                Thread.sleep(50)
            }
        }
        fun time(ms:Long):String { val seconds=ms.coerceAtLeast(0)/1000;return "%02d:%02d:%02d".format(ROOT,seconds/3600,seconds/60%60,seconds%60) }
        fun soap(values:String="")=MockResponse().setBody("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>$values</s:Body></s:Envelope>")
        fun save()=File(out,"result.json").writeText(TestJson.any(mapOf("complete" to complete,"advertisesHls" to dash,
            "stages" to stages,"soapActions" to actions.toList(),"physicalReceiverContacted" to false,"ssdpUsed" to false,
            "onlyProgressiveHeight" to 360,"adaptiveHeight" to 720,"sourceUrl" to sourceUrl.get())))
        fun adaptive(name:String,height:Int,itag:Int):Format {
            val url="$base/$name.mp4"
            val bytes=http.newCall(Request.Builder().url(url).header("Range","bytes=0-32767").build()).execute().use { check(it.isSuccessful);it.body!!.bytes() }
            var at=0;var start=-1;var end=-1
            while(at+8<=bytes.size) { val size=ByteBuffer.wrap(bytes,at,4).int;if(size<8)break
                if(String(bytes,at+4,4,Charsets.US_ASCII)=="sidx") { start=at;end=at+size-1;break };at+=size }
            check(start>0&&end<bytes.size)
            return Format(url=url,itag=itag,width=if(height==720)1280 else if(height==360)640 else 0,height=height,
                fps=if(height>0)24 else 0,bitrate=if(height==720)1_500_000 else if(height==360)500_000 else 128_000,
                codec=if(height>0)"avc1.42c01f" else "mp4a.40.2",mimeType=if(height>0)"video/mp4" else "audio/mp4",
                videoOnly=height>0,audioOnly=height==0,initStart=0,initEnd=start-1,indexStart=start,indexEnd=end,
                sampleRate=if(height==0)48000 else -1,audioChannels=if(height==0)1 else -1)
        }
        fun observed(stage:String,height:Int) {
            var row:Map<String,Any?> = emptyMap()
            main {
                receiver.videoDecoderCounters?.ensureUpdated();receiver.audioDecoderCounters?.ensureUpdated()
                assertEquals(stage,height,receiver.videoSize.height)
                assertTrue(stage,(receiver.videoDecoderCounters?.renderedOutputBufferCount?:0)>0)
                assertTrue(stage,(receiver.audioDecoderCounters?.renderedOutputBufferCount?:0)>0)
                assertNull(receiver.playerError)
                row=mapOf("stage" to stage,"decodedWidth" to receiver.videoSize.width,"decodedHeight" to receiver.videoSize.height,
                    "videoDecoder" to receiver.videoFormat?.codecs,"audioDecoder" to receiver.audioFormat?.codecs,
                    "renderedVideoBuffers" to receiver.videoDecoderCounters?.renderedOutputBufferCount,
                    "renderedAudioBuffers" to receiver.audioDecoderCounters?.renderedOutputBufferCount,"positionMs" to receiver.currentPosition,
                    "sourceActiveQuality" to engine.snapshot.value.activeQuality,
                    "renderedPresentationTimeUs" to renderedPts.get(),"renderedFrameEpoch" to frameEpoch.get(),"epochBeforeCurrentLoad" to epochBeforeLoad.get())
            }
            val bitmap=requireNotNull(instrumentation.uiAutomation.takeScreenshot());var samples=0
            try {
                for(y in 0 until bitmap.height step 8) for(x in 0 until bitmap.width step 8) {
                    val pixel=bitmap.getPixel(x,y)
                    if(if(height==720)Color.red(pixel)>160&&Color.blue(pixel)<80&&Color.green(pixel)<80
                        else Color.blue(pixel)>160&&Color.red(pixel)<80&&Color.green(pixel)<80)samples++
                }
                File(out,"$stage.png").outputStream().use { assertTrue(bitmap.compress(PNG,100,it)) }
            } finally { bitmap.recycle() }
            assertTrue("$stage must display the actually selected color",samples>=128)
            stages+=row+mapOf("actualDisplayColorSamples" to samples);save()
        }
        try {
            activity.scenario.onActivity { host ->
                surface=SurfaceView(host);host.setContentView(surface,FrameLayout.LayoutParams(-1,-1))
                receiver=ExoPlayer.Builder(host).build().apply {
                    volume=0f;setVideoSurfaceView(surface)
                    addListener(object:Player.Listener { override fun onRenderedFirstFrame() { frameEpoch.incrementAndGet() } })
                    setVideoFrameMetadataListener { pts,_,_,_ -> renderedPts.set(pts) }
                }
            }
            server.dispatcher=object:Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse {
                    if(request.path in setOf("/media/master.m3u8", "/media/high.m3u8", "/media/low.m3u8", "/media/audio.m3u8")) {
                        val text = if(request.path == "/media/master.m3u8") """
                            #EXTM3U
                            #EXT-X-VERSION:7
                            #EXT-X-INDEPENDENT-SEGMENTS
                            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",DEFAULT=YES,URI="audio.m3u8"
                            #EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=640x360,CODECS="avc1.42c01f,mp4a.40.2",AUDIO="audio"
                            low.m3u8
                            #EXT-X-STREAM-INF:BANDWIDTH=1600000,RESOLUTION=1280x720,CODECS="avc1.42c01f,mp4a.40.2",AUDIO="audio"
                            high.m3u8
                        """.trimIndent() else {
                            val name = when(request.path) {"/media/high.m3u8" -> "video-720.mp4";"/media/low.m3u8" -> "video-360.mp4";else -> "audio.mp4"}
                            val bytes = media.getValue(name)
                            var at=0
                            while(at+8<=bytes.size) {
                                val size=ByteBuffer.wrap(bytes,at,4).int;check(size>=8)
                                if(String(bytes,at+4,4,Charsets.US_ASCII)=="sidx")break
                                at+=size
                            }
                            check(at>0 && at<bytes.size)
                            """
                                #EXTM3U
                                #EXT-X-VERSION:7
                                #EXT-X-TARGETDURATION:30
                                #EXT-X-MEDIA-SEQUENCE:0
                                #EXT-X-MAP:URI="$name",BYTERANGE="$at@0"
                                #EXTINF:30,
                                #EXT-X-BYTERANGE:${bytes.size-at}@$at
                                $name
                                #EXT-X-ENDLIST
                            """.trimIndent()
                        }
                        return MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(text)
                    }
                    if(request.path.orEmpty().startsWith("/media/")) {
                        val name=request.path!!.substringBefore('?').removePrefix("/media/")
                        val bytes=media[name] ?: return MockResponse().setResponseCode(404)
                        val range=request.getHeader("Range")?.let { Regex("bytes=(\\d+)-(\\d*)").matchEntire(it) }
                        val start=range?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        val end=range?.groupValues?.get(2)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
                        if(start !in bytes.indices||end<start)return MockResponse().setResponseCode(416)
                        val response=MockResponse().setResponseCode(if(range==null)200 else 206)
                            .setHeader("Accept-Ranges","bytes").setHeader("Content-Type",if(name=="audio.mp4")"audio/mp4" else "video/mp4")
                        if(range!=null)response.setHeader("Content-Range","bytes $start-$end/${bytes.size}")
                        if(request.method=="HEAD")return response.setHeader("Content-Length",end-start+1)
                        return response.setBody(okio.Buffer().write(bytes,start,end-start+1))
                    }
                    if(request.method=="GET"&&request.path=="/description.xml")return MockResponse().setBody("""
                        <root xmlns="urn:schemas-upnp-org:device-1-0"><device><friendlyName>Owned isolated renderer</friendlyName><serviceList>
                        <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/av</controlURL></service>
                        <service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><controlURL>/cm</controlURL></service>
                        </serviceList></device></root>
                    """.trimIndent())
                    val action=request.getHeader("SOAPAction").orEmpty().substringAfterLast('#').trim('"');actions+=action
                    if(action=="GetProtocolInfo")return soap("<Source></Source><Sink>http-get:*:video/mp4:*${if(dash) ",http-get:*:application/vnd.apple.mpegurl:*" else ""}</Sink>")
                    val fields=DlnaDescription.values(request.body.readByteArray())
                    var reply=""
                    main { when(action) {
                        "SetAVTransportURI" -> {
                            val uri=fields.getValue("CurrentURI");check(java.net.URI(uri).host in setOf("127.0.0.1",guest));sourceUrl.set(uri)
                            epochBeforeLoad.set(frameEpoch.get())
                            receiver.setMediaItem(MediaItem.fromUri(uri));receiver.prepare()
                        }
                        "Play" -> receiver.play()
                        "Pause" -> receiver.pause()
                        "Stop" -> receiver.stop()
                        "Seek" -> { val values=fields.getValue("Target").split(':').map(String::toLong);receiver.seekTo((values[0]*3600+values[1]*60+values[2])*1000) }
                        "GetTransportInfo" -> reply="<CurrentTransportState>${when {
                            receiver.playbackState==Player.STATE_BUFFERING -> "TRANSITIONING"
                            receiver.playbackState==Player.STATE_READY&&receiver.playWhenReady -> "PLAYING"
                            receiver.playbackState==Player.STATE_READY -> "PAUSED_PLAYBACK"
                            else -> "STOPPED" }}</CurrentTransportState>"
                        "GetPositionInfo" -> reply="<RelTime>${time(receiver.currentPosition)}</RelTime><TrackDuration>${time(receiver.duration)}</TrackDuration><TrackURI>${sourceUrl.get().replace("&","&amp;")}</TrackURI>"
                        else -> error("Unexpected laboratory SOAP action: $action")
                    } }
                    return soap(reply)
                }
            }
            server.start(InetAddress.getByName("0.0.0.0"),0)
            val description=server.url("/description.xml").newBuilder().host(guest).build().toString()
            base=server.url("/media").newBuilder().host(guest).build().toString()
            val device=DLNACast.Device(description,"Owned isolated renderer",guest,true)
            val real=RealDlnaEngine(app)
            // Resolves the interface on the installed product without a new capability return type, so the same test can reproduce old360 and prove new720.
            val isolated=ReflectProxy.newProxyInstance(DlnaEngine::class.java.classLoader,
                arrayOf(DlnaEngine::class.java)) { _, method, values ->
                if(method.name=="search")listOf(device) else try {method.invoke(real,*(values ?: emptyArray()))}
                catch(error:InvocationTargetException) {throw error.targetException}
            } as DlnaEngine
            val formats=listOf(adaptive("video-360",360,136),adaptive("video-720",720,137),adaptive("audio",0,140))
                .map {it.copy(initStart=-1,initEnd=-1,indexStart=-1,indexEnd=-1)}+
                Format(url="$base/muxed-360.mp4",itag=18,width=640,height=360,fps=24,bitrate=500_000,codec="avc1.42c01f",mimeType="video/mp4")
            val stream=Stream().apply { this.formats=formats;hlsUrl="$base/master.m3u8" }
            main {
                val prefs=GlobalContext.get().get<ExtensionManager>();val cache=MemoryJsonCache()
                engine=PlaybackEngine(app,Extractor(streamCache(stream,"Owned HD fixture",30),scope),MediaSourceResolver(PlayerDataSource.create(app,http)),cache,prefs,SponsorBlockManager(http,prefs,scope))
                local=engine.javaClass.getDeclaredField("player").apply { isAccessible=true }.get(engine) as ExoPlayer;local.volume=0f
                val port=ServerSocket(0).use { it.localPort }
                cast=CastController(app,http,proxyFactory={ LocalStreamProxy(app,http,port=port,advertisedHost="127.0.0.1") })
                dlna=DlnaController(app,engine=isolated,scope=controlScope,initLibrary={})
                model=PlayerViewModel(engine,QueueRepository(cache),prefs,cache,cast,dlna,app);store.put("dlna-hd",model)
                model.openVideo("dlnaHd00001");dlna.setDiscoveryEnabled(true)
            }
            await("prepared source and private renderer") { engine.snapshot.value.prepared&&dlna.state.value.devices.size==1 }
            main { model.onCastDevice(dlna.state.value.devices.single().id) }
            await("receiver actual picture and audio",40_000) {
                receiver.audioDecoderCounters?.ensureUpdated();receiver.videoDecoderCounters?.ensureUpdated()
                receiver.isPlaying&&receiver.currentPosition>=500&&(receiver.videoDecoderCounters?.renderedOutputBufferCount?:0)>0&&
                    (receiver.audioDecoderCounters?.renderedOutputBufferCount?:0)>0&&dlna.state.value.session&&frameEpoch.get()>epochBeforeLoad.get()
            }
            val height=if(dash)720 else 360;observed("initial",height)
            val resource=if(dash)"hls/[0-9a-f]{32}/master\\.m3u8" else "stream/v"
            assertTrue("The production proxy token namespace must be retained",
                Regex("^/[0-9a-f]{32}/$resource$").matches(java.net.URI(sourceUrl.get()).path))
            var priorVideo=0;var priorAudio=0
            main { priorVideo=receiver.videoDecoderCounters!!.renderedOutputBufferCount;priorAudio=receiver.audioDecoderCounters!!.renderedOutputBufferCount;dlna.remotePlayer()!!.seekTo(12_000) }
            await("decoded target after seek") {
                receiver.videoDecoderCounters?.ensureUpdated();receiver.audioDecoderCounters?.ensureUpdated()
                receiver.currentPosition in 12_000..16_000&&renderedPts.get() in 12_000_000..16_000_000&&
                    receiver.videoDecoderCounters!!.renderedOutputBufferCount>priorVideo&&receiver.audioDecoderCounters!!.renderedOutputBufferCount>priorAudio
            }
            observed("seek",height)
            if(dash) {
                for((pin,target) in listOf("360p" to 360,"720p" to 720)) {
                    val old=sourceUrl.get();main { model.onQuality(pin) }
                    await("quality $pin actually rendered") {
                        receiver.videoDecoderCounters?.ensureUpdated();receiver.audioDecoderCounters?.ensureUpdated()
                        sourceUrl.get()!=old&&receiver.videoSize.height==target&&receiver.isPlaying&&
                            (receiver.videoDecoderCounters?.renderedOutputBufferCount?:0)>0&&(receiver.audioDecoderCounters?.renderedOutputBufferCount?:0)>0&&frameEpoch.get()>epochBeforeLoad.get()
                    };observed("quality-$target",target)
                }
            }
            assertEquals("One cached capability query, no discovery outside the explicit lab endpoint",1,actions.count { it=="GetProtocolInfo" })
            complete=true;save()
        } finally {
            save()
            main {
                if(::model.isInitialized)model.onCastStop()
                if(::engine.isInitialized) { engine.attachCastPlayer(null);engine.stop() }
                if(::cast.isInitialized) { cast.endSession();cast.stopLink();cast.setDiscoveryEnabled(false) }
                if(::dlna.isInitialized) { dlna.stopCasting();dlna.endSession();dlna.setDiscoveryEnabled(false) }
                store.clear();if(::local.isInitialized)local.release();if(::receiver.isInitialized)receiver.release()
            }
            controlScope.cancel();scope.cancel();http.dispatcher.cancelAll();http.connectionPool.evictAll();server.shutdown()
        }
    }
}
