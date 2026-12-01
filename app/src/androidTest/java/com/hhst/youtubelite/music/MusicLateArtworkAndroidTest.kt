@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R

/** Real UI thumbnail demand, actual owned HTTP bytes and decoder; no preloaded cover or test clock. */
class MusicLateArtworkAndroidTest {
    @get:Rule val animations=SystemAnimationsRule()
    @Test fun aNetworkCoverArrivingWhileTheFingerIsDownKeepsTheMiniSquare() = exercise(true)
    @Test fun aPausedCoverArrivingAfterChevronKeepsTheMiniSquare() = exercise(false)

    private fun exercise(held: Boolean) {
        val requestStarted=CountDownLatch(1);val releaseBody=CountDownLatch(1);val requests=AtomicInteger()
        val logical="https://i.ytimg.com/vi/${if(held) "lateArt0001" else "lateArt0002"}/wide.jpg"
        val bitmap=Bitmap.createBitmap(128,64,Bitmap.Config.ARGB_8888).apply {eraseColor(Color.GREEN)}
        val bytes=ByteArrayOutputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it);it.toByteArray()};bitmap.recycle()
        val server=MockWebServer()
        server.dispatcher=object:Dispatcher() {
            override fun dispatch(request:RecordedRequest):MockResponse {
                check(request.path=="/cover.png")
                requests.incrementAndGet();requestStarted.countDown()
                check(releaseBody.await(8,TimeUnit.SECONDS))
                return MockResponse().setHeader("Content-Type","image/png").setBody(okio.Buffer().write(bytes))
            }
        }
        server.start()
        val imageClient=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).addInterceptor {chain ->
            if(chain.request().url.toString()!=logical)throw IOException("Not this owned artwork fixture")
            chain.proceed(chain.request().newBuilder().url(server.url("/cover.png")).build())
                .newBuilder().request(chain.request()).build()
        }.build()
        // Replace only the lazy holder's volatile transport value; production caches, decoding and UI demand remain in use.
        val holderField=YoutubeThumbnail::class.java.getDeclaredField("http\$delegate").apply {isAccessible=true}
        val holder=holderField.get(null)
        val valueField=holder.javaClass.getDeclaredField("_value").apply {isAccessible=true}
        val original=valueField.get(holder)
        YoutubeThumbnail.clearMemory();valueField.set(holder,imageClient)
        var page:MusicPlayerActivity?=null
        try {
            OfflineWatchFixture("musicTest01").use { fixture ->
                val instrumentation=fixture.instrumentation
                fun main(block:()->Unit)=instrumentation.runOnMainSync(block)
                fun bounds(view:View,tag:String):Rect {
                    var rect=Rect.Zero
                    main {rect=requireNotNull(find(view,tag)).boundsInWindow}
                    return rect
                }
                try {
                ActivityScenario.launch<HomeActivity>(Intent(fixture.app,HomeActivity::class.java)
                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true).putExtra("playback_test",true)).use { scenario ->
                    lateinit var home:HomeActivity;scenario.onActivity {home=it};fixture.await {home.hasWindowFocus()}
                    val monitor=instrumentation.addMonitor(MusicPlayerActivity::class.java.name,null,false)
                    try {
                        main {
                            fixture.model.startPlaylist(listOf(MusicEntry(MusicKind.SONG,"Late network cover",fixture.id,artwork=logical).queueItem("late")!!))
                            fixture.model.onMusicVideoView(false)
                            home.startActivity(MusicPlayerActivity.intent(home).putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true))
                        }
                        page=monitor.waitForActivityWithTimeout(10_000) as MusicPlayerActivity
                    } finally {instrumentation.removeMonitor(monitor)}
                    fixture.await {page!!.hasWindowFocus() && fixture.engine.snapshot.value.isPlaying && find(page!!.window.decorView,"music-media-stage")!=null}
                    assertTrue("The normal image pipeline must request the held HTTP body",requestStarted.await(2,TimeUnit.SECONDS))
                    assertNull("No fixture bitmap may already be cached",YoutubeThumbnail.cachedForDisplay(logical))
                    val before=bounds(page!!.window.decorView,"music-media-stage")
                    var arrivedWithFingerDown=false
                    if(held) {
                        val center=before.center;val down=SystemClock.uptimeMillis()
                        fun send(action:Int,x:Float,y:Float) {
                            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
                            try {instrumentation.sendPointerSync(event)} finally {event.recycle()}
                        }
                        send(MotionEvent.ACTION_DOWN,center.x,center.y)
                        SystemClock.sleep(ViewConfiguration.getLongPressTimeout()+150L)
                        try {
                            repeat(15) {step ->
                                send(MotionEvent.ACTION_MOVE,center.x+100f*(step+1)/15f,center.y+250f*(step+1)/15f)
                                if(step==4) {
                                    releaseBody.countDown()
                                    fixture.await {YoutubeThumbnail.cachedForDisplay(logical)!=null}
                                    val deadline=SystemClock.elapsedRealtime()+1_000
                                    while(greenPixels(fixture)<128 && SystemClock.elapsedRealtime()<deadline)SystemClock.sleep(20)
                                    assertTrue("The actual decoded image must reach the display before ACTION_UP",greenPixels(fixture)>=128)
                                    arrivedWithFingerDown=true
                                }
                                SystemClock.sleep(16)
                            }
                        } finally {send(MotionEvent.ACTION_UP,center.x+100f,center.y+250f)}
                    } else {
                        main {fixture.engine.pause()};fixture.await {!fixture.engine.snapshot.value.isPlaying}
                        val down=SystemClock.uptimeMillis()
                        val node=run {var found:SemanticsNode?=null;main {found=findDescription(page!!.window.decorView,page!!.getString(R.string.a11y_back))};requireNotNull(found)}
                        val point=node.boundsInWindow.center
                        for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,point.x,point.y,0)
                            try {instrumentation.sendPointerSync(event)} finally {event.recycle()}
                        }
                        fixture.await {fixture.model.uiState.value.mini && home.hasWindowFocus()}
                        assertNull(YoutubeThumbnail.cachedForDisplay(logical));releaseBody.countDown()
                    }
                    fixture.await {fixture.model.uiState.value.mini && home.hasWindowFocus() && YoutubeThumbnail.cachedForDisplay(logical)!=null}
                    SystemClock.sleep(500)
                    val mini=bounds(home.window.decorView,"music-mini")
                    assertEquals("A delayed wide encoded image must preserve the square song mini",mini.width,mini.height,2f)
                    val controlsVisible=fixture.model.uiState.value.controlsVisible
                    val coveredBright=greenPixels(fixture,region=mini)
                    val coveredDominant=greenPixels(fixture,minimumGreen=100,region=mini)
                    fun capture(suffix:String) {
                        val image=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                        try {File(fixture.app.filesDir,"late-cover-${if(held) "held" else "chevron"}-$suffix.png").outputStream().use {
                            check(image.compress(Bitmap.CompressFormat.PNG,100,it))
                        }} finally {image.recycle()}
                    }
                    capture("controls")
                    // Mini chrome draws 0x66000000: a pure-green cover is 153, below the original 200 bright-pixel threshold.
                    if(controlsVisible)main {fixture.model.onToggleControls()}
                    fixture.await {!fixture.model.uiState.value.controlsVisible}
                    SystemClock.sleep(300)
                    val uncoveredBright=greenPixels(fixture,region=mini)
                    capture("uncovered")
                    File(fixture.app.filesDir,"late-cover-${if(held) "held" else "chevron"}-pixel-diagnostic.json").writeText(JSONObject()
                        .put("controlsWereVisible",controlsVisible).put("coveredBright",coveredBright)
                        .put("coveredDominant",coveredDominant).put("uncoveredBright",uncoveredBright)
                        .put("miniWidth",mini.width).put("miniHeight",mini.height)
                        .put("unchangedBrightThreshold",200).put("unchangedMinimumPixels",128)
                        .put("pixelsRestrictedToActualMiniBounds",true).toString())
                    assertTrue("The actual late image must be painted in the mini",uncoveredBright>=128)
                    assertEquals(!held,!fixture.engine.snapshot.value.isPlaying)
                    File(fixture.app.filesDir,"late-cover-${if(held) "held" else "chevron"}.json").writeText(JSONObject()
                        .put("complete",true).put("encodedWidth",128).put("encodedHeight",64).put("width",mini.width).put("height",mini.height)
                        .put("actualHttpRequests",requests.get()).put("fingerDownAtActualDecodeAndDisplay",arrivedWithFingerDown)
                        .put("preloadedBitmap",false).put("normalThumbnailPipeline",true).toString())
                    main {fixture.model.onMiniClose();page?.finish()}
                }
                } finally {main {fixture.model.onMiniClose();page?.finish()}}
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {page?.finish()}
            releaseBody.countDown();YoutubeThumbnail.clearMemory();imageClient.dispatcher.cancelAll()
            valueField.set(holder,original);imageClient.connectionPool.evictAll();server.shutdown()
        }
    }

    private fun greenPixels(fixture:OfflineWatchFixture,minimumGreen:Int=200,region:Rect?=null):Int {
        val image=requireNotNull(fixture.instrumentation.uiAutomation.takeScreenshot());var count=0
        try {
            val left=region?.left?.toInt()?.coerceIn(0,image.width) ?: 0
            val top=region?.top?.toInt()?.coerceIn(0,image.height) ?: 0
            val right=region?.right?.toInt()?.coerceIn(left,image.width) ?: image.width
            val bottom=region?.bottom?.toInt()?.coerceIn(top,image.height) ?: image.height
            for(y in top until bottom step 8)for(x in left until right step 8) {
            val p=image.getPixel(x,y);if(Color.green(p)>minimumGreen&&Color.red(p)<40&&Color.blue(p)<40)count++
        }} finally {image.recycle()}
        return count
    }
    private fun findDescription(view:View,text:String):SemanticsNode? = node(view) { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text)==true }
    private fun find(view:View,tag:String):SemanticsNode? = node(view) {it.config.getOrNull(SemanticsProperties.TestTag)==tag}
    private fun node(view:View,predicate:(SemanticsNode)->Boolean):SemanticsNode? {
        fun visit(n:SemanticsNode):SemanticsNode? = if(predicate(n)) n else n.children.firstNotNullOfOrNull(::visit)
        val owner=runCatching {view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner}.getOrNull()
        owner?.let {visit(it.rootSemanticsNode)}?.let {return it}
        if(view is ViewGroup)for(i in 0 until view.childCount)node(view.getChildAt(i),predicate)?.let {return it}
        return null
    }
}
