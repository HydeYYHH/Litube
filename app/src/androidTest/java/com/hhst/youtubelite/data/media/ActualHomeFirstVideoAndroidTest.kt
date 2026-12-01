@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.data.media
import android.content.Intent
import android.os.SystemClock
import android.net.TrafficStats
import android.os.Process
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.hhst.youtubelite.App
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.home.domain.HomeContent
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.engine.PlaybackApi
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import com.hhst.youtubelite.diagnostics.AppLog

class ActualHomeFirstVideoAndroidTest {
 @get:Rule val compose=createEmptyComposeRule()
 @Test fun actualHomeBrowseThenPhysicalFirstCardUsesCurrentVideoOutput()=runBlocking(Dispatchers.IO) {
  val instrumentation=InstrumentationRegistry.getInstrumentation();val context=instrumentation.targetContext;val args=InstrumentationRegistry.getArguments()
  assumeTrue(args.getString("network")=="1"&&args.getString("realHomePlayback")=="1")
  check(Process.myUid()/100000==0&&!ContentSource.fixtures)
  val run=requireNotNull(args.getString("evidenceRun"));require(run.matches(Regex("[A-Za-z0-9_-]+")))
  val out=File(context.filesDir,"actual-home-playback/$run").apply { mkdirs() };val ref=AtomicReference<HomeActivity>()
  val begin=SystemClock.elapsedRealtime();val home=ActivityScenario.launch<HomeActivity>(Intent(context,HomeActivity::class.java)).also { it.onActivity(ref::set) }
  val koin=GlobalContext.get();val engine=koin.get<PlaybackApi>();val model=koin.get<PlayerViewModel>()
  var player:ExoPlayer?=null;var originalVolume=1f;val frames=AtomicLong();var complete=false
  val rows=mutableListOf<Map<String,Any?>>()
  val listener=object:Player.Listener { override fun onRenderedFirstFrame() { frames.incrementAndGet() } }
  fun save() { File(out,"result.json").writeText(TestJson.any(mapOf("complete" to complete,"rows" to rows,"realNetwork" to true,"physicalCardClick" to true,"businessWrites" to false,"tvContacted" to false))) }
  fun await(label:String,timeout:Long=60000,condition:()->Boolean) { val end=SystemClock.elapsedRealtime()+timeout;while(!condition()) { check(SystemClock.elapsedRealtime()<end){label};Thread.sleep(10) } }
  try {
   val app=context.applicationContext as App;runCatching { app.restoreSavedSession().await() };if(!MediaSession.signedIn()) app.restoreSavedSession(retry=true).await();check(MediaSession.signedIn())
   val vm=ref.get().homeViewModel;await("Actual first feed") { (vm.uiState.value.content as? HomeContent.Feed)?.let { !it.refreshing&&it.page.items.any { row->row is FeedItem.Video&&!row.live } }==true }
   compose.onNodeWithTag("home-feed").assertIsDisplayed()
   rows+=mapOf("path" to "home.firstFeed","elapsedMs" to SystemClock.elapsedRealtime()-begin);save()
   val first=(vm.uiState.value.content as HomeContent.Feed).page.items.filterIsInstance<FeedItem.Video>().first { !it.live }
   val rx=TrafficStats.getUidRxBytes(Process.myUid());val tx=TrafficStats.getUidTxBytes(Process.myUid());delay(3000)
   rows+=mapOf("path" to "home.threeSecondsBrowse","uidRxBytes" to TrafficStats.getUidRxBytes(Process.myUid())-rx,"uidTxBytes" to TrafficStats.getUidTxBytes(Process.myUid())-tx,"selectedId" to first.id);save()
   instrumentation.runOnMainSync { engine.stop();player=engine.javaClass.getDeclaredField("player").apply { isAccessible=true }.get(engine) as ExoPlayer;originalVolume=player!!.volume;player!!.volume=0f;player!!.addListener(listener) }
   val before=frames.get();val at=SystemClock.elapsedRealtime()
   compose.onNodeWithTag("home-feed").performScrollToNode(hasTestTag("feed-item-${first.id}"))
   compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("feed-item-${first.id}"))).onFirst().performClick()
   val dispatched=SystemClock.elapsedRealtime()-at;var ready=false;val end=at+45000
   while(!ready&&SystemClock.elapsedRealtime()<end) {
    compose.mainClock.advanceTimeByFrame();instrumentation.runOnMainSync {
     val snapshot=engine.snapshot.value;val tracks=player!!.currentTracks.groups.filter { it.type==C.TRACK_TYPE_VIDEO }.sumOf { group->(0 until group.length).count(group::isTrackSelected) }
     ready=snapshot.prepared&&snapshot.isPlaying&&snapshot.error==null&&snapshot.videoId==first.id&&snapshot.firstFrameRendered&&frames.get()>before&&tracks>0
    };if(!ready) delay(20)
   }
   val snapshot=engine.snapshot.value;rows+=mapOf("path" to "home.firstCard.actualVideo","elapsedMs" to SystemClock.elapsedRealtime()-at,"inputDispatchMs" to dispatched,"selectedId" to first.id,"playingId" to snapshot.videoId,"ready" to ready,"currentOutputFirstFrameRendered" to snapshot.firstFrameRendered,"newFrames" to frames.get()-before,"quality" to snapshot.activeQuality);save();assertTrue("Actual current first video output",ready);complete=true
  } finally {
   save();instrumentation.runOnMainSync { player?.let { it.removeListener(listener);it.volume=originalVolume };model.onMiniClose();engine.stop() }
   instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);delay(500)
   File(out,"diagnostic.zip").writeBytes(AppLog.export(context).readBytes());home.close()
  }
 }
}
