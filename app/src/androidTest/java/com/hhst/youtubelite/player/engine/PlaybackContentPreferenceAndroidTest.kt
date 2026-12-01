@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.hhst.youtubelite.core.JsonCache
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.player.QueueItem
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import com.hhst.youtubelite.player.PREF_TTL_MS

class PlaybackContentPreferenceAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun session(f: OfflineWatchFixture, block: () -> Unit) {
        ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(f.app)
            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)).use { block() }
    }

    private fun item(f: OfflineWatchFixture, kind: MusicKind, id: String = f.id) = MusicEntry(kind, "Content $kind", id).queueItem(kind.name)!!

    private fun open(f: OfflineWatchFixture, item: QueueItem, seconds: Long? = null) {
        f.instrumentation.runOnMainSync {
            f.model.onMiniClose()
            f.model.startPlaylist(listOf(item), startSeconds = seconds)
        }
        compose.waitForIdle()
        f.await { f.engine.snapshot.value.prepared && f.engine.snapshot.value.isPlaying }
    }

    @Test fun reopeningSongsStartsAtZeroWhileVideoAndPodcastResumeAndExplicitTimeWins() {
        OfflineWatchFixture("musicTest01").use { f -> session(f) {
            val reads = AtomicInteger()
            f.stubRemoteResume { reads.incrementAndGet(); 60_000L }
            f.instrumentation.runOnMainSync {
                f.prefs.setEnabled(PreferenceKeys.REMEMBER_LAST_POSITION, true)
                f.prefs.setEnabled(PreferenceKeys.REMEMBER_MUSIC_POSITION, false)
                f.prefs.setEnabled(PreferenceKeys.REMEMBER_PODCAST_POSITION, true)
            }
            open(f, item(f, MusicKind.SONG))
            assertTrue(f.engine.snapshot.value.positionMs < 5_000)
            assertEquals(0, reads.get())
            open(f, QueueItem("videoTest01", title = "Ordinary video"))
            f.await { abs(f.engine.snapshot.value.positionMs - 60_000) < 3_000 }
            assertEquals(1, reads.get())
            open(f, item(f, MusicKind.EPISODE, "episodeT001"))
            f.await { abs(f.engine.snapshot.value.positionMs - 60_000) < 3_000 }
            assertEquals(2, reads.get())
            open(f, item(f, MusicKind.SONG), seconds = 15L)
            f.await { abs(f.engine.snapshot.value.positionMs - 15_000) < 3_000 }
            assertEquals("Explicit time bypasses account resume", 2, reads.get())
            f.liveStream = true
            open(f, QueueItem("liveTest001", title = "Live video"))
            assertTrue(f.engine.snapshot.value.isLive)
            f.instrumentation.runOnMainSync {
                val player = f.engine.javaClass.getDeclaredField("player").apply { isAccessible=true }
                    .get(f.engine) as ExoPlayer
                val window = player.currentTimeline.getWindow(player.currentMediaItemIndex,Timeline.Window())
                assertTrue("The fixture must expose a real live HLS window",window.isLive)
                assertEquals("Live must start at its advertised live edge, not the account's 60-second offset",
                    window.defaultPositionMs.toDouble(),player.currentPosition.toDouble(),3_000.0)
            }
        } }
    }

    @Test fun changingMusicSurfacesKeepsCurrentProgressButChoosingTheSongAgainRestartsIt() {
        OfflineWatchFixture("musicTest01").use { f -> session(f) {
            f.instrumentation.runOnMainSync { f.prefs.setEnabled(PreferenceKeys.REMEMBER_MUSIC_POSITION, false) }
            val song = item(f, MusicKind.SONG)
            open(f, song, seconds = 60L)
            f.instrumentation.runOnMainSync { f.engine.setSpeed(1.25f); f.model.onPlayPause() }
            f.await { f.engine.snapshot.value.speed == 1.25f && !f.engine.snapshot.value.isPlaying }
            val pausedAt = f.engine.snapshot.value.positionMs
            for (video in listOf(true, false)) {
                f.instrumentation.runOnMainSync { f.model.onMusicVideoView(video) }
                compose.waitForIdle()
                f.await { f.engine.snapshot.value.prepared && !f.engine.snapshot.value.isBuffering }
                assertTrue("Song/Video is the same session", abs(f.engine.snapshot.value.positionMs - pausedAt) < 2_000)
                assertEquals("Output changes retain the current session speed",1.25f,f.engine.snapshot.value.speed,.01f)
                assertFalse(f.engine.snapshot.value.isPlaying)
            }
            f.instrumentation.runOnMainSync { f.model.onPlayPause() }
            f.await { f.engine.snapshot.value.isPlaying }
            assertTrue(abs(f.engine.snapshot.value.positionMs - pausedAt) < 3_000)
            f.instrumentation.runOnMainSync { f.model.onQueueEntry(song.entryId) }
            compose.waitForIdle()
            f.await { f.engine.snapshot.value.positionMs < 5_000 && f.engine.snapshot.value.isPlaying }
        } }
    }

    @Test fun rememberedSpeedsStayWithinTheirContentAndTemporaryDoubleSpeedIsNotStored() {
        OfflineWatchFixture("musicTest01").use { f -> session(f) {
            val cache = GlobalContext.get().get<JsonCache>()
            val keys = listOf("player:speed", "player:music_speed", "player:podcast_speed")
            val old = keys.associateWith { cache.get(it, String::class.java) }
            try {
                f.instrumentation.runOnMainSync {
                    keys.forEach(cache::invalidate)
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_PLAYBACK_SPEED, true)
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_MUSIC_SPEED, false)
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_PODCAST_SPEED, true)
                }
                val video = QueueItem(f.id, title = "Ordinary video")
                open(f, video)
                f.instrumentation.runOnMainSync { f.engine.setSpeed(1.75f) }
                f.await { f.engine.snapshot.value.speed == 1.75f }
                open(f, item(f, MusicKind.SONG))
                assertEquals(1f, f.engine.snapshot.value.speed, .01f)
                f.instrumentation.runOnMainSync { f.engine.setSpeed(1.25f) }
                f.instrumentation.runOnMainSync {
                    val song=item(f,MusicKind.SONG)
                    f.model.startPlaylist(listOf(song.copy(entryId="song-a"),song.copy(entryId="song-b")))
                    f.engine.setSpeed(1.25f)
                    f.model.onQueueEntry("song-b")
                }
                f.await { f.model.uiState.value.queueEntryId=="song-b" && f.engine.snapshot.value.speed==1f }
                open(f, item(f, MusicKind.VIDEO))
                assertEquals(1f, f.engine.snapshot.value.speed, .01f)
                open(f, item(f, MusicKind.EPISODE))
                assertEquals(1f, f.engine.snapshot.value.speed, .01f)
                f.instrumentation.runOnMainSync {
                    f.engine.setSpeed(1.5f)
                    f.engine.setSpeedHold(true)
                    f.engine.setSpeed(2f)
                    f.engine.setSpeedHold(false)
                }
                open(f, video)
                assertEquals(1.75f, f.engine.snapshot.value.speed, .01f)
                open(f, item(f, MusicKind.EPISODE))
                assertEquals(1.5f, f.engine.snapshot.value.speed, .01f)
            } finally {
                f.instrumentation.runOnMainSync { old.forEach { (key, value) ->
                    if (value == null) cache.invalidate(key) else cache.put(key, value, PREF_TTL_MS)
                } }
            }
        } }
    }

    @Test fun musicAudioQualityUsesItsOwnPreferenceAndReportsTheDecodedBitrate() {
        OfflineWatchFixture("musicTest01", audioBitrates = listOf(128_000,64_000)).use { f -> session(f) {
            val cache=GlobalContext.get().get<JsonCache>()
            val keys=listOf("player:audio_quality","player:quality")
            val old=keys.associateWith { cache.get(it,String::class.java) }
            fun awaitBitrate(bitrate:Int) = f.await {
                f.model.uiState.value.audioBitrate==bitrate &&
                    f.engine.snapshot.value.diagnostics.audioBitrate?.let { it in (bitrate*.9).toInt()..(bitrate*1.1).toInt() }==true
            }
            try {
                f.instrumentation.runOnMainSync {
                    f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY,true)
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_QUALITY,false)
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_AUDIO_QUALITY,true)
                    cache.put("player:audio_quality","64000",PREF_TTL_MS)
                }
                open(f,item(f,MusicKind.SONG))
                awaitBitrate(64_000)
                assertEquals(64_000,f.engine.snapshot.value.audioQualityBitrate)
                f.instrumentation.runOnMainSync {
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_AUDIO_QUALITY,false)
                    f.prefs.setEnabled(PreferenceKeys.REMEMBER_QUALITY,true)
                    cache.put("player:audio_quality","128000",PREF_TTL_MS)
                    cache.put("player:quality","360p",PREF_TTL_MS)
                }
                open(f,item(f,MusicKind.SONG,"musicTest02"))
                awaitBitrate(128_000)
                assertNull(f.engine.snapshot.value.audioQualityBitrate)
                f.instrumentation.runOnMainSync { f.model.onAudioQuality(64_000) }
                awaitBitrate(64_000)
                assertEquals("128000",cache.get("player:audio_quality",String::class.java))
                assertEquals("360p",cache.get("player:quality",String::class.java))
            } finally {
                f.instrumentation.runOnMainSync { old.forEach { (key,value) ->
                    if(value==null) cache.invalidate(key) else cache.put(key,value,PREF_TTL_MS)
                } }
            }
        } }
    }
}
