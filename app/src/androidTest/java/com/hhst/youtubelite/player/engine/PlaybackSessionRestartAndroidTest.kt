@file:AndroidxOptIn(UnstableApi::class)
package com.hhst.youtubelite.player.engine
import java.util.concurrent.ConcurrentLinkedQueue

import androidx.activity.ComponentActivity
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.*
import com.hhst.youtubelite.player.datasource.MediaSourceResolver
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import com.hhst.youtubelite.player.sponsor.SponsorBlockManager
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Same test APK runs against the unchanged old engine and the bounded recovery candidate. */
class PlaybackSessionRestartAndroidTest {
    @get:Rule val activity=ActivityScenarioRule(ComponentActivity::class.java)
    @Test fun retiredPreparationRecoversOnceWithoutPublishingTheRetiredSource() {
        Fixture(false).use { f ->
            val publications=AtomicInteger()
            f.main { engine.onWatchContext={_,_,_->publications.incrementAndGet()};engine.play(A) }
            if (InstrumentationRegistry.getArguments().getString("expectedSessionRecovery")=="0") {
                val failed=f.await { it.error!=null }
                assertFalse(failed.prepared);assertEquals(1,f.reads(A));assertEquals(0,publications.get())
                assertTrue(requireNotNull(failed.failureReport).text.contains("SESSION_CHANGED_OR_CANCELLED"))
            } else {
                val ready=f.await { it.prepared && it.isPlaying }
                f.awaitAudio();assertNull(ready.error);assertNull(ready.failureReport)
                assertEquals(2,f.reads(A));assertEquals(1,publications.get())
            }
        }
    }
    @Test fun replacingTheIntentWhileTheOldSessionFailsDoesNotRetryOrPublishIt() {
        Fixture(true).use { f ->
            val publications=ConcurrentLinkedQueue<String>()
            f.main { engine.onWatchContext={id,_,_->publications.add(id)};engine.play(A) }
            assertTrue(f.entered.await(15,TimeUnit.SECONDS))
            f.main { engine.play(B) };f.release.countDown()
            val ready=f.await { it.videoId==B && it.prepared && it.isPlaying }
            f.awaitAudio();assertNull(ready.error);assertEquals(1,f.reads(A));assertEquals(1,f.reads(B))
            assertEquals(listOf(B),publications.toList())
        }
    }
    private class Fixture(private val blocked:Boolean):Closeable {
        private val instrumentation=InstrumentationRegistry.getInstrumentation()
        private val app=instrumentation.targetContext
        private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        private val prefs=GlobalContext.get().get<ExtensionManager>()
        private val previous=listOf(PreferenceKeys.SKIP_SPONSORS,PreferenceKeys.SKIP_SELF_PROMO,PreferenceKeys.SKIP_POI_HIGHLIGHT).associateWith(prefs::isEnabled)
        private val http=OkHttpClient()
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        private val attempts=ConcurrentHashMap<String,AtomicInteger>()
        fun reads(id:String)=attempts[id]?.get()?:0
        private val audio=instrumentation.context.assets.open("player/audio-original/audio.ts").use { it.readBytes() }
        private val server=MockWebServer().apply {
            dispatcher=object:Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse = if(request.requestUrl?.encodedPath=="/audio.ts")
                    MockResponse().setHeader("Content-Type","video/mp2t").setBody(Buffer().write(audio))
                else MockResponse().setHeader("Content-Type","application/vnd.apple.mpegurl").setBody("#EXTM3U\n#EXT-X-TARGETDURATION:21\n#EXTINF:20.0,\naudio.ts\n#EXT-X-ENDLIST\n")
            };start()
        }
        private val session=YoutubeWebSession("session-restart-fixture",WebAccount.ANONYMOUS,0,null,null,null,"visitor","fixture-UA",0,null,"fixture",JsonObject(emptyMap())) { "" }
        private val stream=Stream().apply {
            hlsUrl=server.url("/master.m3u8").toString()
            hlsRequestPlan=MediaRequestPlan(session,StreamClient.VISIONOS,MediaProtocol.HLS,MediaRange.NONE)
        }
        private val plans=YoutubeMediaRequests({true},ExtractionDiagnostics())
        private val extractor=Extractor(object:Cache by streamCache(stream) {
            override fun getMetadata(videoId:String)=Metadata().apply { id=videoId;title=videoId;duration=20 }
            override fun getChapters(videoId:String)=ChapterList()
            override fun getStream(videoId:String):Stream {
                val attempt=attempts.computeIfAbsent(videoId){AtomicInteger()}.incrementAndGet()
                if(videoId==A && attempt==1) {
                    if(blocked) { entered.countDown();check(release.await(15,TimeUnit.SECONDS)) }
                    throw IOException("SESSION_CHANGED_OR_CANCELLED")
                }
                return stream
            }
        },scope)
        lateinit var engine:PlaybackEngine
        private lateinit var player:ExoPlayer
        init {
            previous.keys.forEach { prefs.setEnabled(it,false) }
            instrumentation.runOnMainSync {
                engine=PlaybackEngine(app,extractor,MediaSourceResolver(PlayerDataSource.create(app,http,plans)),MemoryJsonCache(),prefs,SponsorBlockManager(http,prefs,scope))
                player=engine.javaClass.getDeclaredField("player").apply { isAccessible=true }.get(engine) as ExoPlayer
            }
        }
        fun main(action:Fixture.()->Unit)=instrumentation.runOnMainSync { action() }
        fun await(predicate:(PlaybackSnapshot)->Boolean):PlaybackSnapshot=runBlocking { withTimeout(15_000){engine.snapshot.first(predicate)} }
        fun awaitAudio() {
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
            var rendered=0
            while(System.nanoTime()<deadline) {
                main { rendered=player.audioDecoderCounters?.renderedOutputBufferCount?:0 }
                if(rendered>0)return
                Thread.sleep(50)
            }
            assertTrue("An actual decoded audio buffer is required",rendered>0)
        }
        override fun close() {
            release.countDown();main { engine.stop();player.release() };scope.cancel()
            http.connectionPool.evictAll();http.dispatcher.executorService.shutdown();server.shutdown()
            previous.forEach { (key,value)->prefs.setEnabled(key,value) }
        }
    }
    private companion object { const val A="sessionA001";const val B="sessionB001" }
}
