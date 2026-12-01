@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music
import android.view.KeyEvent.KEYCODE_BACK

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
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
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MusicMiniArtworkCropAndroidTest {
    @get:Rule val animations = SystemAnimationsRule()

    @Test fun changingTracksInMiniKeepsTheSquareCropWithoutARetainedCover() {
        val image=Bitmap.createBitmap(128,64,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val bytes=ByteArrayOutputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it);it.toByteArray() }
        image.recycle()
        val art1="https://i.ytimg.com/vi/musicTest01/mini-square.jpg"
        val art2="https://i.ytimg.com/vi/musicTest02/mini-square.jpg"
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Wide artwork fixture").body(bytes.toResponseBody()).build()
        }.build()
        runBlocking { for (url in listOf(art1,art2)) requireNotNull(YoutubeThumbnail.load(url,1024,YoutubeThumbnail.version.value,client)) }
        OfflineWatchFixture("musicTest01").use { fixture ->
            ActivityScenario.launch<HomeActivity>(Intent(fixture.app,HomeActivity::class.java)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true).putExtra("playback_test",true)).use { source ->
                lateinit var home:HomeActivity;source.onActivity { home=it };fixture.await { home.hasWindowFocus() }
                val monitor=fixture.instrumentation.addMonitor(MusicPlayerActivity::class.java.name,null,false)
                var host:MusicPlayerActivity?=null
                try {
                    fixture.instrumentation.runOnMainSync {
                        fixture.model.startPlaylist(listOf(
                            MusicEntry(MusicKind.SONG,"First","musicTest01",artwork=art1).queueItem("first")!!,
                            MusicEntry(MusicKind.SONG,"Next","musicTest02",artwork=art2).queueItem("next")!!))
                        home.startActivity(MusicPlayerActivity.intent(home).putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true))
                    }
                    host=requireNotNull(monitor.waitForActivityWithTimeout(10_000)) as MusicPlayerActivity
                    fixture.await { host!!.hasWindowFocus() && WatchTransition.musicCover("musicTest01",art1)!=null && fixture.engine.snapshot.value.isPlaying }
                    fixture.instrumentation.sendKeyDownUpSync(KEYCODE_BACK)
                    fixture.await { fixture.model.uiState.value.mini && home.hasWindowFocus() }
                    fixture.instrumentation.runOnMainSync { fixture.model.onQueueEntry("next") }
                    fixture.await { fixture.model.uiState.value.queueEntryId=="next" && fixture.engine.snapshot.value.isPlaying }
                    assertNull("A track changed only inside mini has no Music-page retained bitmap",WatchTransition.musicCover("musicTest02",art2))
                    SystemClock.sleep(700)
                    var rect=Rect.Zero
                    fixture.instrumentation.runOnMainSync { rect=requireNotNull(findTag(home.window.decorView,"music-mini")).boundsInWindow }
                    val bitmap=requireNotNull(fixture.instrumentation.uiAutomation.takeScreenshot())
                    val pixels=JSONArray();var allGreen=true
                    try {
                        for (fraction in listOf(.2f,.5f,.8f)) {
                            val x=(rect.left+rect.width*.32f).toInt();val y=(rect.top+rect.height*fraction).toInt()
                            val p=bitmap.getPixel(x,y)
                            val match=Color.green(p)>100 && Color.green(p)>maxOf(Color.red(p),Color.blue(p))+80
                            allGreen=allGreen&&match
                            pixels.put(JSONObject().put("x",x).put("y",y).put("argb",p).put("green",match))
                        }
                        File(fixture.app.filesDir,"music-mini-fallback.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
                    } finally { bitmap.recycle() }
                    File(fixture.app.filesDir,"music-mini-fallback.json").writeText(JSONObject().put("width",rect.width).put("height",rect.height)
                        .put("actualEncodedRatio",2).put("retainedCover",false).put("samples",pixels).put("squareCropFilled",allGreen).toString())
                    assertEquals("The next track retains the square Music cover shape",rect.width,rect.height,2f)
                    assertTrue("Fallback artwork must fill the same square crop as the Music page, including top and bottom",allGreen)
                } finally {
                    fixture.instrumentation.runOnMainSync { host?.takeUnless { it.isDestroyed }?.finish() }
                    fixture.instrumentation.removeMonitor(monitor)
                }
            }
        }
    }

    private fun findTag(view:View,tag:String):SemanticsNode? {
        fun match(node:SemanticsNode):SemanticsNode? = if(node.config.getOrNull(SemanticsProperties.TestTag)==tag) node else node.children.firstNotNullOfOrNull(::match)
        val owner=runCatching { view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner }.getOrNull()
        owner?.let { match(it.rootSemanticsNode) }?.let { return it }
        if(view is ViewGroup) for(i in 0 until view.childCount) findTag(view.getChildAt(i),tag)?.let { return it }
        return null
    }
}
