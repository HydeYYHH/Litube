@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine

import android.os.Process
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.ui.ActivityMediaActionExecutor
import com.hhst.youtubelite.ui.MediaActionItem
import com.hhst.youtubelite.ui.MediaActionKind
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.GlobalContext

class PlainWatchQueueIntentAndroidTest {
    @Test fun nextWhileCurrentIsOutsideSavedQueueKeepsCurrentAndReallyPlaysNext() = exercise("outside")
    @Test fun appendKeepsTheExplicitVideoPlaylistThenPlaysTheAppend() = exercise("playlist")
    @Test fun nextUsesActualWatchRatherThanTheSavedQueueCursor() = exercise("saved-cursor")

    private fun exercise(mode: String) {
        assertEquals("Only the isolated lab user may run this test", 10, Process.myUid() / 100000)
        assertTrue(ContentSource.fixtures)
        OfflineWatchFixture("queueView01").use { f ->
            val queue = GlobalContext.get().get<QueueRepository>()
            val next = "queueNext01"
            val last = "queueLast01"
            val saved = "queueOld001"
            val output = JSONObject().put("complete", false).put("mode", mode)
                .put("actualProductionExecutor", true).put("publicWrites", false)
            try {
                f.instrumentation.runOnMainSync {
                    f.prefs.setEnabled(PreferenceKeys.ENABLE_AUTOPLAY, false)
                    if (mode == "saved-cursor") {
                        queue.setEnabled(true)
                        queue.add(QueueItem(saved, VideoId.watchUrl(saved), "Saved cursor"))
                        f.model.onQueueEntry(saved)
                    }
                }
                f.launch()
                f.await { f.engine.snapshot.value.videoId == f.id && f.engine.snapshot.value.isPlaying &&
                    f.engine.snapshot.value.firstFrameRendered }
                f.instrumentation.runOnMainSync {
                    if (mode == "playlist") f.model.startPlaylist(listOf(
                        QueueItem(f.id, f.url, "First"), QueueItem(next, VideoId.watchUrl(next), "Second")))
                }
                val before = f.engine.mediaPrepareCount
                val target = if (mode == "playlist") last else next
                f.instrumentation.runOnMainSync {
                    ActivityMediaActionExecutor(f.activity).execute(
                        MediaActionItem(target, "Requested $target"),
                        if (mode == "playlist") MediaActionKind.Queue else MediaActionKind.PlayNext)
                }
                assertEquals("Explicit queue edit must bind the actual current entry", f.id,
                    f.model.uiState.value.queueEntryId)
                assertEquals("Editing the queue must not reprepare current video", before, f.engine.mediaPrepareCount)
                assertEquals(f.id, f.engine.snapshot.value.videoId)
                assertTrue(f.engine.snapshot.value.firstFrameRendered)
                val ids = queue.state.value.items.map { it.videoId }
                assertEquals(if (mode == "playlist") listOf(f.id, next, last)
                    else if (mode == "saved-cursor") listOf(saved, f.id, next) else listOf(f.id, next), ids)
                f.instrumentation.runOnMainSync { f.model.onNext() }
                f.await { f.engine.snapshot.value.videoId == next && f.engine.snapshot.value.isPlaying &&
                    f.engine.snapshot.value.firstFrameRendered }
                assertTrue(f.engine.snapshot.value.videoWidth > 0 && f.engine.snapshot.value.videoHeight > 0)
                if (mode == "playlist") {
                    f.instrumentation.runOnMainSync { f.model.onNext() }
                    f.await { f.engine.snapshot.value.videoId == last && f.engine.snapshot.value.isPlaying &&
                        f.engine.snapshot.value.firstFrameRendered }
                }
                output.put("complete", true).put("currentNotRestarted", true)
                    .put("decodedTarget", f.engine.snapshot.value.videoId).put("queueSize", ids.size)
            } finally {
                File(f.app.filesDir, "plain-watch-queue-$mode.json").writeText(output.toString())
            }
        }
    }
}

