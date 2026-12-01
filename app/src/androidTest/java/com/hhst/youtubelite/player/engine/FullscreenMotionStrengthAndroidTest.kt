@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine
import android.os.ParcelFileDescriptor.AutoCloseInputStream

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.PhoneWindow
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.navigation.DisplayMotionRecording
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Observe real decoded markers; decoder-buffer dimensions alone cannot prove picture magnification. */
class FullscreenMotionStrengthAndroidTest {
    @get:Rule val animations=SystemAnimationsRule()

    @Test fun decodedMarkersShowEntryMagnificationAndExitDropWithoutRepreparing() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val automation=instrumentation.uiAutomation
        fun shell(command:String)=AutoCloseInputStream(
            automation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }
        val rotation=shell("settings get system accelerometer_rotation")
        val confirmation=shell("settings get secure immersive_mode_confirmations")
        val run=InstrumentationRegistry.getArguments().getString("evidenceRun") ?: "unlabelled"
        val report=JSONObject().put("run",run)
        PhoneWindow.enter()
        shell("settings put system accelerometer_rotation 0")
        shell("settings put secure immersive_mode_confirmations confirmed")
        try {
            OfflineWatchFixture("motionFs001",videoAsset="player/fullscreen-motion/markers.ts").use { f ->
                f.launch()
                f.await { f.engine.snapshot.value.firstFrameRendered && f.surface()?.let(f.model::hasRenderedFrame)==true }
                fun hideChrome() {
                    instrumentation.runOnMainSync { f.model.onHideControls() }
                    f.await { !f.model.uiState.value.controlsVisible }
                    SystemClock.sleep(400)
                }
                fun markers(stage:String):Pair<Float,Float> {
                    val bitmap=requireNotNull(automation.takeScreenshot())
                    try {
                        File(f.app.filesDir,"fullscreen-strength-$run-$stage.png").outputStream().use {
                            bitmap.compress(Bitmap.CompressFormat.PNG,100,it)
                        }
                        val pixels=IntArray(bitmap.width*bitmap.height)
                        bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                        var leftX=0L;var rightX=0L;var allY=0L;var left=0;var right=0
                        pixels.forEachIndexed { index,color ->
                            if(Color.red(color)>160 && Color.blue(color)>160 && Color.green(color)<70) {
                                val x=index%bitmap.width;val y=index/bitmap.width
                                if(x<bitmap.width/2) { left++;leftX+=x } else { right++;rightX+=x }
                                allY+=y
                            }
                        }
                        assertTrue("Both real video markers must be visible: $stage left=$left right=$right",left>=128&&right>=128)
                        val separation=rightX.toFloat()/right-leftX.toFloat()/left
                        val centerY=allY.toFloat()/(left+right)
                        report.put(stage,JSONObject().put("separationPx",separation).put("centerYPx",centerY)
                            .put("leftPixels",left).put("rightPixels",right))
                        return separation to centerY
                    } finally { bitmap.recycle() }
                }
                fun point():Pair<Float,Float> {
                    var result=0f to 0f
                    instrumentation.runOnMainSync {
                        val surface=requireNotNull(f.surface());val at=IntArray(2);surface.getLocationOnScreen(at)
                        result=(at[0]+surface.width/2f) to (at[1]+surface.height/2f)
                    }
                    return result
                }
                var down=0L;var x=0f;var y=0f;var pressed=false
                fun send(action:Int,delta:Float=0f) {
                    if(action==MotionEvent.ACTION_DOWN) { down=SystemClock.uptimeMillis();pressed=true }
                    val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y+delta,0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                    if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL) pressed=false
                }
                val recording=DisplayMotionRecording("strength-$run")
                try {
                    hideChrome()
                    val before=markers("entry-before")
                    val prepares=f.engine.mediaPrepareCount
                    val origin=point();x=origin.first;y=origin.second
                    send(MotionEvent.ACTION_DOWN)
                    for(step in 1..10) { send(MotionEvent.ACTION_MOVE,-400f*step/10);SystemClock.sleep(40) }
                    SystemClock.sleep(120)
                    val held=markers("entry-held")
                    assertFalse(f.model.uiState.value.fullscreen)
                    report.put("entryMagnification",held.first/before.first)
                    send(MotionEvent.ACTION_UP,-400f)
                    f.await { f.model.uiState.value.fullscreen && f.activity.resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE }
                    SystemClock.sleep(400)
                    hideChrome()
                    val full=markers("exit-before")
                    val fullscreenOrigin=point();x=fullscreenOrigin.first;y=fullscreenOrigin.second
                    send(MotionEvent.ACTION_DOWN)
                    for(step in 1..10) { send(MotionEvent.ACTION_MOVE,300f*step/10);SystemClock.sleep(40) }
                    SystemClock.sleep(120)
                    val lowered=markers("exit-held")
                    assertTrue(f.model.uiState.value.fullscreen)
                    report.put("exitDropPx",lowered.second-full.second)
                    send(MotionEvent.ACTION_UP,300f)
                    f.await { !f.model.uiState.value.fullscreen }
                    assertEquals("Both gestures must retain the prepared decoder",prepares,f.engine.mediaPrepareCount)
                    assertTrue("The actual decoded picture must magnify before release",held.first>before.first*1.03f)
                    assertTrue("The actual decoded picture must descend before release",lowered.second>full.second+5f)
                    report.put("functionalPassed",true)
                } finally {
                    if(pressed) send(MotionEvent.ACTION_CANCEL)
                    report.put("video",recording.stop().absolutePath)
                    recording.close()
                    File(f.app.filesDir,"fullscreen-strength-$run.json").writeText(report.toString())
                }
            }
        } finally {
            shell("settings put system accelerometer_rotation $rotation")
            shell(if(confirmation=="null") "settings delete secure immersive_mode_confirmations" else "settings put secure immersive_mode_confirmations $confirmation")
            PhoneWindow.exit()
        }
    }
}
