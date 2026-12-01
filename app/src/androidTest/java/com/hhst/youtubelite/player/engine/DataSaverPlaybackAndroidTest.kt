@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player.engine

import android.os.SystemClock
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DataSaverPlaybackAndroidTest {
    @get:Rule val activity = ActivityScenarioRule(ComponentActivity::class.java)

    @Test fun changingDataSaverChangesReadAheadWithoutReplacingThePlayer() {
        val saving = AtomicBoolean(false)
        val control = DataSavingLoadControl(saving::get)
        val id = PlayerId("data-saver-regression")
        val timeline = SinglePeriodTimeline(120_000_000L, true, false, false, null,
            MediaItem.fromUri("https://fixture.invalid/media"))
        fun parameters(bufferUs: Long, playing: Boolean = true, speed: Float = 1f,
                       rebuffering: Boolean = false) = LoadControl.Parameters(id, timeline,
            MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)), 0, bufferUs,
            speed, playing, rebuffering, C.TIME_UNSET, C.TIME_UNSET)
        control.onPrepared(id)
        try {
            assertTrue(control.shouldContinueLoading(parameters(15_000_000)))
            saving.set(true)
            assertFalse(control.shouldContinueLoading(parameters(15_000_000)))
            assertTrue(control.shouldContinueLoading(parameters(9_000_000)))
            assertTrue(control.shouldContinueLoading(parameters(15_000_000, speed = 2f)))
            assertFalse(control.shouldContinueLoading(parameters(20_000_000, speed = 2f)))
            assertFalse(control.shouldContinueLoading(parameters(500_000, playing = false)))
            assertTrue(control.shouldContinueLoading(parameters(400_000, playing = false)))
            assertTrue(control.shouldContinueLoading(parameters(500_000)))
            assertFalse(control.shouldStartPlayback(parameters(400_000)))
            assertTrue(control.shouldStartPlayback(parameters(500_000)))
            assertTrue(control.shouldStartPlayback(parameters(4_000_000, rebuffering = true)))
            assertFalse(control.shouldContinuePreloading(id, timeline,
                MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)), 0))
            saving.set(false)
            assertTrue(control.shouldContinueLoading(parameters(15_000_000)))
        } finally {
            control.onReleased(id)
        }
    }

    @Test fun dataSaverReadsFewerMediaBytesAtTheSameSelectedQuality() {
        val normal = readAhead(false)
        val saving = readAhead(true)
        DeviceEvidence.writeJson("data-saver-playback.json",
            """{"normalMediaBytes":${normal.bytes},"savingMediaBytes":${saving.bytes},"normalBufferMs":${normal.bufferMs},"savingBufferMs":${saving.bufferMs},"selectedHeight":${saving.height}}""")
        assertEquals(360, normal.height)
        assertEquals(normal.height, saving.height)
        // HLS discontinuities can restrict bufferedPosition to the current period.
        // Count transferred media to verify that later segments were not prefetched.
        assertEquals("Both runs must use the same encoded media", normal.segmentBytes, saving.segmentBytes)
        assertEquals("Data saver must read only the first 20-second segment", saving.segmentBytes, saving.bytes)
        assertTrue("Data saver loaded past the first 20-second segment: $saving", saving.bufferMs <= 21_000)
        assertTrue("Data saver must reduce actual media reads: normal=$normal saving=$saving",
            saving.bytes > 0 && normal.bytes >= saving.bytes * 2)
    }

    private data class ReadAhead(val bytes: Long, val bufferMs: Long, val height: Int, val segmentBytes: Long)

    private fun readAhead(saving: Boolean): ReadAhead {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val segment = instrumentation.context.assets.open("player/quality-recovery/360.ts").use { it.readBytes() }
        val bytes = AtomicLong()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.requestUrl!!.encodedPath.endsWith(".ts")) {
                        MockResponse().setHeader("Content-Type", "video/mp2t").setBody(Buffer().write(segment))
                    } else {
                        MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(buildString {
                            append("#EXTM3U\n#EXT-X-TARGETDURATION:20\n#EXT-X-PLAYLIST-TYPE:VOD\n")
                            repeat(6) { index ->
                                if (index > 0) append("#EXT-X-DISCONTINUITY\n")
                                append("#EXTINF:20.0,\nsegment-$index.ts\n")
                            }
                            append("#EXT-X-ENDLIST\n")
                        })
                    }
            }
            start()
        }
        val transfers = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) = Unit
            override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) = Unit
            override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, count: Int) {
                if (network && spec.uri.path?.endsWith(".ts") == true) bytes.addAndGet(count.toLong())
            }
        }
        var player: ExoPlayer? = null
        try {
            val mediaUri = server.url("/media.m3u8").toString()
            activity.scenario.onActivity { screen ->
                val surface = SurfaceView(screen)
                screen.setContentView(surface)
                player = ExoPlayer.Builder(app).setLoadControl(DataSavingLoadControl({ saving })).build().apply {
                    setVideoSurfaceView(surface)
                    setMediaSource(HlsMediaSource.Factory(DefaultHttpDataSource.Factory().setTransferListener(transfers))
                        .createMediaSource(MediaItem.fromUri(mediaUri)))
                    playWhenReady=true
                    prepare()
                }
            }
            val deadline = SystemClock.elapsedRealtime() + 15_000
            var stable = 0
            var result: ReadAhead? = null
            while (stable < 10 && SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync {
                    val active = player!!
                    assertEquals("Fixture playback failed", null, active.playerError)
                    if (active.playbackState == Player.STATE_READY && !active.isLoading) {
                        stable++
                        result = ReadAhead(bytes.get(), active.bufferedPosition - active.currentPosition,
                            active.videoFormat?.height ?: 0, segment.size.toLong())
                    } else stable = 0
                }
                if (stable < 10) Thread.sleep(50)
            }
            assertTrue("Read-ahead did not settle", stable >= 10)
            return result!!
        } finally {
            instrumentation.runOnMainSync { player?.release() }
            server.shutdown()
        }
    }
}
