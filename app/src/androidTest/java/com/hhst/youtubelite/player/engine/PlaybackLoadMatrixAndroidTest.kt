@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.data.media.*
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.service.PlaybackCommandRouter
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.shorts.domain.ShortsAction
import java.io.File
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Actual production decoder timing. Caller/UI route checks belong to the enclosing round too. */
class PlaybackLoadMatrixAndroidTest {
    private val rows = JSONArray()
    private val seen = mutableSetOf<String>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun videoShortsAndMusicExerciseTheirCompleteEngineEntryPaths() {
        val app = instrumentation.targetContext
        val report = File(app.filesDir, "playback-load-matrix.json")
        var traffic:PlaybackTraffic?=null
        try {
            OfflineWatchFixture("matrixVid01", audioBitrates = listOf(128_000, 64_000)).use { f ->
                traffic=f.traffic
                f.instrumentation.runOnMainSync {
                    f.prefs.setEnabled(PreferenceKeys.MUSIC_AUTOPLAY, false)
                    f.prefs.setEnabled(PreferenceKeys.ENABLE_AUTOPLAY, false)
                    f.prefs.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
                }
                measure(f, "video.native.cold") { f.launch(awaitReady = false) }
                measure(f, "video.seek.forward", position = 45_000) { main { f.model.onSeek(45_000) } }
                measure(f, "video.seek.backward", position = 5_000) { main { f.model.onSeek(5_000) } }
                val prepared = f.engine.mediaPrepareCount
                measure(f, "video.same_id.reuse") { main { f.model.openVideo(f.id) } }
                assertEquals(prepared, f.engine.mediaPrepareCount)
                measure(f, "video.explicit_zero", position = 0) { main { f.model.openVideo(f.id, 0L) } }
                measure(f, "video.timestamp", position = 25_000) { main { f.model.openVideo(f.id, 25L) } }
                measure(f, "video.related.replace", id = "matrixVid02") { main { f.model.openVideo("matrixVid02") } }
                val videos = listOf(QueueItem(f.id), QueueItem("matrixVid02"))
                measure(f, "video.playlist.play_all") { main { f.model.startPlaylist(videos) } }
                measure(f, "video.playlist.next", id = "matrixVid02") { main { f.model.onNext() } }
                measure(f, "video.playlist.previous") { main { f.model.onPrevious() } }
                measure(f, "video.playlist.selected", id = "matrixVid02") { main { f.model.startPlaylist(videos, startId = "matrixVid02") } }
                measure(f, "video.playlist.shuffle", id = null) { main { f.model.startPlaylist(videos, shuffle = true) } }
                main { PlaybackCommandRouter.pause() }
                f.await { !f.engine.snapshot.value.isPlaying }
                measure(f, "video.notification.resume", id = null) { main { PlaybackCommandRouter.play() } }
                main { f.model.onMiniClose() }
                measure(f, "video.closed.reopen", id = null) { main { f.model.openVideo(requireNotNull(f.engine.snapshot.value.videoId)) } }
                PlaybackCatalogFixture(f).use {
                measure(f, "video.live.slow_resume", id = "liveVid0001") {
                    main { f.model.onMiniClose(); f.liveStream = true }
                    f.stubRemoteResume { delay(3_000); 40_000L }
                    main { f.model.openVideo("liveVid0001") }
                }
                f.restoreRemoteResume()
                repeat(2) { sample ->
                    main { f.model.onMiniClose() }
                    f.stubRemoteResume { delay(3_000); 40_000L }
                    val id = "liveVid000${sample + 2}"
                    measure(f, "video.live.slow_resume.repeat${sample + 1}", id = id) { main { f.model.openVideo(id) } }
                    f.restoreRemoteResume()
                }
                main { f.model.onMiniClose() }
                f.stubRemoteResume { 40_000L }
                measure(f, "video.live.fast_resume", id = "liveVid0004") { main { f.model.openVideo("liveVid0004") } }
                f.restoreRemoteResume()
                main { f.model.onMiniClose(); f.liveStream = false; f.prefs.setEnabled(PreferenceKeys.REMEMBER_LAST_POSITION, false) }
                    music(f)
                    shorts(f)
                }
            }
            assertEquals("Every decoder path must run once before the enclosing round can count", REQUIRED, seen)
        } finally {
            report.writeText(JSONObject().put("paths", rows).put("complete", seen == REQUIRED)
                .put("scope", "production decoder and native Shorts; caller routing is a separate mandatory round gate")
                .put("mediaTraffic",traffic?.report())
                .put("required", JSONArray(REQUIRED.toList())).toString())
        }
    }

    private fun music(f: OfflineWatchFixture) {
        val first = MusicEntry(MusicKind.SONG, "Song one", f.id).queueItem("song-one")!!
        val next = MusicEntry(MusicKind.SONG, "Song two", "matrixVid02").queueItem("song-two")!!
        val repeat = first.copy(entryId = "song-repeat")
        var scenario: ActivityScenario<MusicPlayerActivity>? = null
        lateinit var host: MusicPlayerActivity
        main { f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true) }
        try {
            measure(f, "music.song.single", audio = true) {
                main { f.model.startPlaylist(listOf(first)) }
                assertEquals("The explicit music program must be selected before opening its host", first.videoId, f.model.uiState.value.videoId)
                scenario = ActivityScenario.launch(MusicPlayerActivity.intent(f.app)
                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true))
                scenario!!.onActivity { host = it }
                assertEquals("Opening the music host must preserve the selected program", first.videoId, f.model.uiState.value.videoId)
            }
            measure(f, "music.seek.forward", audio = true, position = 7_000) { main { f.model.onSeek(7_000) } }
            measure(f, "music.seek.backward", audio = true, position = 1_000) { main { f.model.onSeek(1_000) } }
            measure(f, "music.playlist.play_all", audio = true) { main { f.model.startPlaylist(listOf(first, next, repeat)) } }
            measure(f, "music.queue.next", id = next.videoId, audio = true) { main { f.model.onNext() } }
            measure(f, "music.queue.repeated_id", audio = true) { main { f.model.onNext() } }
            assertEquals(repeat.entryId, f.model.uiState.value.queueEntryId)
            measure(f, "music.queue.previous", id = next.videoId, audio = true) { main { f.model.onPrevious() } }
            measure(f, "music.playlist.selected", id = next.videoId, audio = true) {
                main { f.model.startPlaylist(listOf(first, next), startEntryId = next.entryId) }
            }
            measure(f, "music.playlist.shuffle", id = null, audio = true) { main { f.model.startPlaylist(listOf(first, next), shuffle = true) } }
            measure(f, "music.timestamp", audio = true, position = 4_000) { main { f.model.startPlaylist(listOf(first), startSeconds = 4) } }
            measure(f, "music.quality.64", audio = true, audioBitrate = 64_000) { main { f.model.onAudioQuality(64_000) } }
            f.await { f.engine.snapshot.value.diagnostics.audioBitrate?.let { it in 57_600..70_400 } == true }
            val before = f.engine.mediaPrepareCount
            measure(f, "music.quality.reselect", audio = true) { main { f.model.onAudioQuality(64_000) } }
            assertEquals(before, f.engine.mediaPrepareCount)
            measure(f, "music.quality.auto", audio = true, audioBitrate = 128_000) { main { f.model.onAudioQuality(null) } }
            measure(f, "music.audio_to_video", activity = host) { main { f.model.onMusicVideoView(true) } }
            measure(f, "music.video_to_audio", audio = true) { main { f.model.onMusicVideoView(false) } }
            val episode = MusicEntry(MusicKind.EPISODE, "Podcast episode", f.id).queueItem("episode")!!
            measure(f, "music.podcast.episode", audio = true) { main { f.model.startPlaylist(listOf(episode)) } }
            val video = MusicEntry(MusicKind.VIDEO, "Music video", f.id).queueItem("music-video")!!
            measure(f, "music.video.entry", audio = true) { main { f.model.startPlaylist(listOf(video)) } }
            main { PlaybackCommandRouter.pause() }
            f.await { !f.engine.snapshot.value.isPlaying }
            measure(f, "music.notification.resume", audio = true) { main { PlaybackCommandRouter.play() } }
            measure(f, "music.radio.seed", audio = true) { main { f.model.startMusicRadio(first) } }
            f.await { f.model.musicPlayback?.state?.value?.let { !it.loading && !it.failed } == true }
            try {
                main {
                    f.liveStream = true
                    // Resumed-music controls opt into account resume; new-install songs start over.
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_MUSIC_POSITION, true)
                }
                for (audioOnly in listOf(true, false)) {
                    main {
                        f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, audioOnly)
                        f.model.onMusicVideoView(!audioOnly)
                    }
                    f.await {
                        val state = f.engine.snapshot.value
                        state.prepared && state.isPlaying && if (audioOnly) state.diagnostics.audioCodec != null
                        else surface(host.window.decorView)?.let(f.model::hasRenderedFrame) == true
                    }
                    val mode = if (audioOnly) "audio" else "video"
                    repeat(4) { sample ->
                        val id = "liveMus000${sample + if (audioOnly) 1 else 5}"
                        val slow = sample < 3
                        val suffix = if (!slow) "fast_resume" else if (sample == 0) "slow_resume" else "slow_resume.repeat$sample"
                        val item = MusicEntry(if (audioOnly) MusicKind.SONG else MusicKind.VIDEO,
                            "Live $mode $sample", id).queueItem("live-$id")!!
                        f.stubRemoteResume { if (slow) delay(3_000); 40_000L }
                        try {
                            val prepares = f.engine.mediaPrepareCount
                            measure(f, "music.live.$mode.$suffix", id = id, audio = audioOnly, activity = host, live = true) {
                                main {
                                    f.model.startPlaylist(listOf(item))
                                    // A different music entry opens its cover; explicitly request its video presentation.
                                    f.model.onMusicVideoView(!audioOnly)
                                    assertEquals(!audioOnly, f.model.uiState.value.musicVideoView)
                                }
                            }
                            assertEquals("Each live music source must prepare exactly once", prepares + 1, f.engine.mediaPrepareCount)
                            assertTrue("Live remote-resume controls require an authenticated identity", MediaSession.signedIn())
                        } finally { f.restoreRemoteResume() }
                    }
                }
            } finally {
                main {
                    f.liveStream = false
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_LAST_POSITION, false)
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_MUSIC_POSITION, false)
                    f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
                }
            }
            main { f.model.onMiniClose() }
        } finally { scenario?.close() }
    }

    private fun shorts(f: OfflineWatchFixture) {
        for (seed in listOf(true, false)) {
                var scenario: ActivityScenario<ShortsActivity>? = null
                lateinit var host: ShortsActivity
                measure(f, if (seed) "shorts.seeded.native" else "shorts.global.native", activityProvider = { host }) {
                    scenario = ActivityScenario.launch(ShortsActivity.intent(f.app, if (seed) f.id else null))
                    scenario!!.onActivity { host = it }
                }
                try {
                    if (!seed) {
                        measure(f, "shorts.neighbor.native", id = "matrixVid02", activity = host) {
                            main { host.shortsViewModel.onAction(ShortsAction.SelectItem("matrixVid02")) }
                        }
                    }
                } finally { main { f.model.stopOnExit() }; scenario?.close() }
            }
    }

    private fun measure(f: OfflineWatchFixture, path: String, id: String? = f.id, audio: Boolean = false,
        position: Long? = null, activity: Activity? = null, activityProvider: (() -> Activity)? = null,
        audioBitrate: Int? = null, live: Boolean? = null, action: () -> Unit) {
        check(path !in seen)
        val initialPrepare = f.engine.mediaPrepareCount
        val trafficBefore=f.traffic.snapshot()
        val started = SystemClock.elapsedRealtimeNanos()
        action()
        var ready = false
        var sourceReadyMs: Double? = null
        val until = SystemClock.elapsedRealtime() + 30_000
        while (!ready && SystemClock.elapsedRealtime() < until) {
            main {
                val state = f.engine.snapshot.value
                if (sourceReadyMs == null && f.engine.mediaPrepareCount > initialPrepare)
                    sourceReadyMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                val target = activityProvider?.invoke() ?: activity ?: f.activity
                ready = (id == null || state.videoId == id) && state.error == null && state.isPlaying && state.prepared &&
                    (live == null || state.isLive == live) &&
                    (position == null || state.positionMs in position + 80..position + 2_000) &&
                    (audioBitrate == null || f.model.uiState.value.audioBitrate == audioBitrate &&
                        state.diagnostics.audioBitrate?.let { it in audioBitrate * 9 / 10..audioBitrate * 11 / 10 } == true) &&
                    (if (audio) state.positionMs > (position ?: 0L) + 80 && state.diagnostics.audioCodec != null
                     else surface(target.window.decorView)?.let(f.model::hasRenderedFrame) == true)
            }
            if (!ready) SystemClock.sleep(10)
        }
        val state = f.engine.snapshot.value
        val row = JSONObject().put("path", path).put("elapsedMs", (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
            .put("ready", ready).put("prepares", f.engine.mediaPrepareCount - initialPrepare)
            .put("sourceReadyMs", sourceReadyMs)
            .put("audio", audio).put("positionMs", state.positionMs).put("videoId", state.videoId)
            .put("audioBitrate", state.diagnostics.audioBitrate).put("audioCodec", state.diagnostics.audioCodec)
            .put("signedIn", MediaSession.signedIn()).put("live", state.isLive)
            .put("error", state.error?.toString())
            .put("mediaTrafficDuringReadyWait",f.traffic.delta(trafficBefore))
        rows.put(row)
        instrumentation.sendStatus(2, Bundle().apply { putString("playbackPath", row.toString()) })
        assertTrue("$path failed: $state", ready)
        seen += path
    }

    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun surface(view: View): SurfaceView? {
        if (view is SurfaceView && view.isShown) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) surface(view.getChildAt(i))?.let { return it }
        return null
    }

    companion object {
        private val REQUIRED = setOf(
            "video.native.cold", "video.seek.forward", "video.seek.backward", "video.same_id.reuse", "video.explicit_zero",
            "video.timestamp", "video.related.replace", "video.playlist.play_all", "video.playlist.next", "video.playlist.previous",
            "video.playlist.selected", "video.playlist.shuffle", "video.notification.resume", "video.live.slow_resume",
            "video.closed.reopen",
            "video.live.slow_resume.repeat1", "video.live.slow_resume.repeat2", "video.live.fast_resume",
            "music.song.single", "music.seek.forward", "music.seek.backward", "music.playlist.play_all", "music.queue.next",
            "music.queue.repeated_id", "music.queue.previous", "music.playlist.selected", "music.playlist.shuffle", "music.timestamp",
            "music.quality.64", "music.quality.reselect", "music.quality.auto", "music.audio_to_video", "music.video_to_audio",
            "music.live.audio.slow_resume", "music.live.audio.slow_resume.repeat1", "music.live.audio.slow_resume.repeat2", "music.live.audio.fast_resume",
            "music.live.video.slow_resume", "music.live.video.slow_resume.repeat1", "music.live.video.slow_resume.repeat2", "music.live.video.fast_resume",
            "music.podcast.episode", "music.video.entry", "music.notification.resume", "music.radio.seed", "shorts.seeded.native", "shorts.global.native", "shorts.neighbor.native")
    }
}
