@file:AndroidxOptIn(UnstableApi::class)
package com.hhst.youtubelite.cast
import java.util.concurrent.atomic.AtomicBoolean

import androidx.activity.ComponentActivity
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.cast.protocol.CastDeviceAuth
import com.hhst.youtubelite.cast.protocol.CastV2Session
import com.hhst.youtubelite.cast.protocol.Proto
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.player.engine.CastSource
import fi.iki.elonen.NanoHTTPD
import android.os.SystemClock
import java.io.File
import org.json.JSONObject
import java.net.Proxy
import java.util.Date
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class CastVmAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** End-to-end against an independently packaged receiver; the host keeps that receiver in front. */
    @Test fun castSessionPlaysPausesSeeksAndDisconnects() {
        assumeTrue("Run explicitly with -e castVm 1",
            InstrumentationRegistry.getArguments().getString("castVm") == "1")
        val audioOnly = InstrumentationRegistry.getArguments().getString("castVmAudioOnly") == "1"
        val receiverName = InstrumentationRegistry.getArguments().getString("castVmId")
            ?.let { "Cast VM $it" } ?: "Cast VM"
        val video = CastVmFixture.bytes("cast-video.mp4")
        val audio = CastVmFixture.bytes("cast-audio.m4a")
        val upstream = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response {
                val bytes = if (session.uri == "/v") video else audio
                val mime = if (session.uri == "/v") "video/mp4" else "audio/mp4"
                val range = session.headers["range"]?.removePrefix("bytes=")?.split('-')
                val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                val end = (range?.getOrNull(1)?.toIntOrNull() ?: bytes.lastIndex).coerceAtMost(bytes.lastIndex)
                return newFixedLengthResponse(if (range == null) Response.Status.OK else Response.Status.PARTIAL_CONTENT,
                    mime, bytes.copyOfRange(start, end + 1).inputStream(), (end - start + 1).toLong()).apply {
                    addHeader("Accept-Ranges", "bytes")
                    if (range != null) addHeader("Content-Range", "bytes $start-$end/${bytes.size}")
                }
            }
        }
        upstream.start()
        val media = CastVmFixture.media()
        fun format(token: String, videoTrack: Boolean): Format {
            val track = media.getJSONObject(if (videoTrack) "v" else "a")
            return Format(url = "http://127.0.0.1:${upstream.listeningPort}/$token",
                width = if (videoTrack) 320 else 0, height = if (videoTrack) 180 else 0,
                bitrate = if (videoTrack) 600000 else 70000, fps = if (videoTrack) 24 else 0,
                codec = if (videoTrack) "avc1.42c00c" else "mp4a.40.2",
                mimeType = if (videoTrack) "video/mp4" else "audio/mp4",
                videoOnly = videoTrack, audioOnly = !videoTrack, initStart = 0,
                initEnd = track.getInt("initEnd"), indexStart = track.getInt("indexStart"),
                indexEnd = track.getInt("indexEnd"), sampleRate = if (videoTrack) -1 else 44100,
                audioChannels = if (videoTrack) -1 else 1)
        }
        val source = CastSource("vm-fixture", if (audioOnly) "VM AAC" else "VM H.264 + AAC", 30, if (audioOnly) null else format("v", true), format("a", false), "VM fixture")
        lateinit var controller: CastController
        var failed = false
        val receiverSeekAck = AtomicBoolean(false)
        compose.runOnUiThread {
            controller = CastController(compose.activity.applicationContext, OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(), sessionFactory = { host, port, listener ->
                CastV2Session(host, port, CastV2Session.DEFAULT_MEDIA_RECEIVER_APP_ID, object : CastV2Session.Listener by listener {
                    override fun onMediaStatus(playerState: String?, positionMs: Long, durationMs: Long, idleReason: String?) {
                        if (playerState == "PLAYING" && positionMs >= 9800) receiverSeekAck.set(true)
                        listener.onMediaStatus(playerState, positionMs, durationMs, idleReason)
                    }
                }, CastVmFixture.authenticator())
            })
            controller.onSessionFailed = { failed = true }
            controller.onSessionStarted = { assertTrue(controller.startCasting(source, 0)) }
            controller.initialize()
            controller.setDiscoveryEnabled(true)
        }
        fun await(timeout: Long, condition: () -> Boolean) {
            compose.waitUntil(timeout) {
                var ready = false
                compose.runOnUiThread { ready = condition() }
                ready
            }
        }
        val metrics = JSONObject().put("audioOnly", audioOnly).put("receiverName", receiverName)
        var stageStarted = SystemClock.elapsedRealtimeNanos()
        try {
            await(30000) { controller.state.value.devices.any { it.name == receiverName } }
            metrics.put("discoveryMs", (SystemClock.elapsedRealtimeNanos() - stageStarted) / 1_000_000.0)
            stageStarted = SystemClock.elapsedRealtimeNanos()
            compose.runOnUiThread { controller.selectDevice(controller.state.value.devices.first { it.name == receiverName }.id) }
            await(45000) { failed || controller.remotePlayer()?.playbackState == Player.STATE_READY }
            assertFalse("Authentication/launch/load failed", failed)
            metrics.put("loadReadyMs", (SystemClock.elapsedRealtimeNanos() - stageStarted) / 1_000_000.0)
            await(15000) { (controller.remotePlayer()?.currentPosition ?: 0) > 1500 }
            stageStarted = SystemClock.elapsedRealtimeNanos()
            compose.runOnUiThread { controller.remotePlayer()!!.pause() }
            await(10000) { controller.remotePlayer()?.playWhenReady == false }
            metrics.put("pauseClientStateMs", (SystemClock.elapsedRealtimeNanos() - stageStarted) / 1_000_000.0)
            stageStarted = SystemClock.elapsedRealtimeNanos()
            compose.runOnUiThread { controller.remotePlayer()!!.seekTo(10000) }
            await(10000) { (controller.remotePlayer()?.currentPosition ?: 0) >= 9800 }
            metrics.put("seekClientStateMs", (SystemClock.elapsedRealtimeNanos() - stageStarted) / 1_000_000.0)
            stageStarted = SystemClock.elapsedRealtimeNanos()
            compose.runOnUiThread { controller.remotePlayer()!!.play() }
            await(10000) { controller.remotePlayer()?.isPlaying == true }
            metrics.put("resumeClientStateMs", (SystemClock.elapsedRealtimeNanos() - stageStarted) / 1_000_000.0)
            await(15000) { receiverSeekAck.get() }
            metrics.put("receiverSeekAcknowledged", true)
            compose.runOnUiThread { controller.endSession() }
            assertFalse(controller.state.value.chromecastSession)
            File(compose.activity.filesDir, "cast-vm-metrics.json").writeText(metrics.put("complete", true).toString())
        } finally {
            compose.runOnUiThread { controller.endSession(); controller.setDiscoveryEnabled(false) }
            upstream.stop()
        }
    }

    @Test fun deviceAuthRejectsInvalidResponses() {
        val nonce = ByteArray(16) { it.toByte() }
        val response = CastVmFixture.response(nonce)
        CastDeviceAuth.verify(response, CastVmFixture.tls, nonce, listOf(CastVmFixture.root), CastVmFixture.root, CastVmFixture.fixedTime)
        fun rejected(action: () -> Unit) { assertTrue("Invalid authentication accepted", runCatching(action).isFailure) }
        rejected { CastDeviceAuth.verify(response, CastVmFixture.tls, nonce, now = CastVmFixture.fixedTime) }
        rejected { CastDeviceAuth.verify(response, CastVmFixture.tls, ByteArray(16), listOf(CastVmFixture.root), CastVmFixture.root, CastVmFixture.fixedTime) }
        rejected { CastDeviceAuth.verify(CastVmFixture.response(nonce, wrongSignature = true), CastVmFixture.tls, nonce, listOf(CastVmFixture.root), CastVmFixture.root, CastVmFixture.fixedTime) }
        rejected { CastDeviceAuth.verify(response, CastVmFixture.tls, nonce, listOf(CastVmFixture.root), CastVmFixture.root, Date(0)) }
        rejected { CastDeviceAuth.verify(CastVmFixture.response(nonce, revoked = true), CastVmFixture.tls, nonce, listOf(CastVmFixture.root), CastVmFixture.root, CastVmFixture.fixedTime) }
    }

    @Test fun legacyDeviceAuthUsesProtocolDefaultsAndStillVerifiesTheSignedPeer() {
        val nonce = ByteArray(16) { it.toByte() }
        fun verify(response: ByteArray) = CastDeviceAuth.verify(response, CastVmFixture.tls, nonce,
            listOf(CastVmFixture.root), CastVmFixture.root, CastVmFixture.fixedTime)
        verify(CastVmFixture.response(nonce, legacy = true))
        assertTrue(runCatching { verify(CastVmFixture.response(nonce, legacy = true, wrongSignature = true)) }.isFailure)
        assertTrue(runCatching { verify(CastVmFixture.response(nonce, legacy = true, revoked = true)) }.isFailure)
        // Omitting a nonce must never turn a modern SHA256 response into legacy authentication.
        val modern = Proto.parse(CastVmFixture.response(nonce))
        val missingNonce = Proto.encode(*modern.filterKeys { it != 5 }.flatMap { (field, values) ->
            values.map { field to it }
        }.toTypedArray())
        assertTrue(runCatching { verify(missingNonce) }.isFailure)
    }
}
