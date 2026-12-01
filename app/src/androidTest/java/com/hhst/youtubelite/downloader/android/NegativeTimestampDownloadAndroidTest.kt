@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.downloader.android

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.downloader.core.MuxResult
import com.hhst.youtubelite.downloader.io.DownloadFinalizerImpl
import com.hhst.youtubelite.downloader.io.MediaFileIo
import com.hhst.youtubelite.extractor.ExtractionTestActivity
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic FFmpeg AVC/AAC inputs with a 250 ms edit and valid negative decoder preroll. */
class NegativeTimestampDownloadAndroidTest {
    @get:Rule val activity = ActivityScenarioRule(ExtractionTestActivity::class.java)

    @Test fun editedAudioExportsWithItsPresentationTimeline() = verify("edited_aac.m4a", true)
    @Test fun editedVideoAndAudioExportWithTheirRelativeTimeline() = verify("edited_avc_aac.mp4", false)

    private data class Timeline(val track: MediaFileIo.Track, val times: List<Long>, val hash: String) {
        fun presentationTimes(): List<Long> {
            val delay = if (MimeTypes.isAudio(track.mime.orEmpty()) && track.format.sampleRate > 0)
                track.format.encoderDelay * 1_000_000L / track.format.sampleRate else 0L
            return times.map { it - delay }
        }
        fun json() = JSONObject().put("mime", track.mime).put("samples", times.size)
            .put("error", track.error).put("encoderDelay", track.format.encoderDelay)
            .put("encoderPadding", track.format.encoderPadding).put("sampleRate", track.format.sampleRate)
            .put("presentationTimesUs", JSONArray(presentationTimes())).put("payloadSha256", hash)
    }

    private fun timeline(file: File): List<Timeline> {
        val tracks = MediaFileIo.scan(file)
        val times = tracks.associate { it.id to mutableListOf<Long>() }
        val hashes = tracks.associate { it.id to MessageDigest.getInstance("SHA-256") }
        MediaFileIo.read(file, onSample = { id, time, _, bytes ->
            times.getValue(id).add(time)
            hashes.getValue(id).update(bytes)
        })
        return tracks.map { Timeline(it, times.getValue(it.id),
            hashes.getValue(it.id).digest().joinToString("") { byte -> "%02x".format(byte) }) }
    }

    private fun verify(asset: String, audioOnly: Boolean) = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val dir = File(instrumentation.targetContext.filesDir, "negative-timestamp").apply { mkdirs() }
        val input = File(dir, "input-$asset")
        val output = File(dir, "output-$asset")
        val report = JSONObject().put("asset", asset).put("audioOnly", audioOnly)
        try {
            instrumentation.context.assets.open("downloader/media/$asset").use { source ->
                input.outputStream().use(source::copyTo)
            }
            val before = timeline(input)
            report.put("input", JSONArray(before.map(Timeline::json)))
            assertTrue("The real extractor must expose negative preroll: $report",
                before.any { it.times.any { time -> time < 0 } })
            decodeAndSeek(input, audioOnly)
            report.put("inputDecodedAndSeeked", true)
            val result = DownloadFinalizerImpl().muxAndVerify(listOf(input), output, audioOnly)
            report.put("muxResult", result.toString())
            assertTrue("Valid edited input must export: $report", result is MuxResult.Ok)
            val after = timeline(output)
            report.put("output", JSONArray(after.map(Timeline::json)))
            assertEquals(before.map { it.track.mime }, after.map { it.track.mime })
            before.zip(after).forEach { (source, exported) ->
                assertEquals("Do not drop preroll or media packets", source.times.size, exported.times.size)
                assertEquals("Remux must retain encoded media", source.hash, exported.hash)
                source.presentationTimes().zip(exported.presentationTimes()).forEachIndexed { index, (a, b) ->
                    assertTrue("Preserve ${source.track.mime} presentation at sample $index: $a vs $b",
                        abs(a - b) <= 250L)
                }
            }
            decodeAndSeek(output, audioOnly)
            report.put("decodedAndSeeked", true)
        } finally {
            File(dir, "$asset.json").writeText(report.toString())
        }
    }

    private fun decodeAndSeek(file: File, audioOnly: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val frames = AtomicInteger()
        val error = AtomicReference<String>()
        lateinit var player: ExoPlayer
        activity.scenario.onActivity { host ->
            player = ExoPlayer.Builder(host).build().apply {
                volume = 0f
                setVideoSurfaceView(host.surface)
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { frames.incrementAndGet() }
                    override fun onPlayerError(failure: PlaybackException) { error.set(failure.errorCodeName) }
                })
                setMediaItem(MediaItem.fromUri(file.toURI().toString()))
                prepare()
                play()
            }
        }
        fun await(label: String, predicate: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + 10_000L
            while (SystemClock.elapsedRealtime() < until) {
                assertNull(error.get())
                var ready = false
                instrumentation.runOnMainSync { ready = predicate() }
                if (ready) return
                SystemClock.sleep(30)
            }
            fail(label)
        }
        try {
            await("Exported audio/video must reach real decoders") {
                player.isPlaying && (player.audioDecoderCounters?.also { it.ensureUpdated() }
                    ?.renderedOutputBufferCount ?: 0) > 0 && (audioOnly || frames.get() > 0)
            }
            val previousFrames = frames.get()
            instrumentation.runOnMainSync { player.seekTo(1_000) }
            await("Seeking the exported file must resume decoding") {
                player.playbackState == Player.STATE_READY && player.isPlaying &&
                    player.currentPosition >= 900 && (audioOnly || frames.get() > previousFrames)
            }
        } finally { instrumentation.runOnMainSync { player.release() } }
    }
}
