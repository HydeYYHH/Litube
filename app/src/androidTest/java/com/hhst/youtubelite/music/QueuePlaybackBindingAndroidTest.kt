@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import android.graphics.Bitmap
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import com.hhst.youtubelite.player.surface.LibraryQueueSheet
import com.hhst.youtubelite.ui.theme.AppTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import androidx.test.platform.app.InstrumentationRegistry

/** Real music queue sheet, actual playback, and the saved cursor are checked separately. */
class QueuePlaybackBindingAndroidTest {
    @get:Rule val compose=createEmptyComposeRule()

    @Test fun outsidePlaybackRemovesTheOldMarkerAndTappingTheSavedRowPlaysIt() {
        OfflineWatchFixture("musicTest01").use { f ->
            val first=MusicEntry(MusicKind.SONG,"First song",f.id).queueItem("first")!!
            val second=first.copy(title="Second occurrence",entryId="repeat")
            ActivityScenario.launch<ComponentActivity>(Intent(f.app,ComponentActivity::class.java)).use { host ->
                val queue=GlobalContext.get().get<QueueRepository>()
                f.instrumentation.runOnMainSync {
                    queue.replace(listOf(first,second))
                    queue.setEnabled(true)
                    f.model.onQueueEntry("first")
                }
                f.await { f.engine.snapshot.value.isPlaying && f.model.uiState.value.queueEntryId=="first" }
                f.instrumentation.runOnMainSync { f.model.openVideo("outside0001") }
                f.await { f.engine.snapshot.value.isPlaying && f.model.uiState.value.videoId=="outside0001" && f.model.uiState.value.music==null }
                assertEquals("The saved cursor remains available","first",queue.state.value.currentEntryId)
                assertNull("Outside playback cannot claim a queue entry",f.model.uiState.value.queueEntryId)
                // Ordinary video correctly leaves the music host; the library queue host still contains the user's saved music cursor.
                host.onActivity { activity -> activity.setContent { AppTheme {
                    LibraryQueueSheet(onDismiss={},onPlay={},onPlayMusic={})
                } } }
                compose.onNodeWithTag("queue-row-first").assertIsDisplayed()
                compose.onNodeWithText(f.app.getString(R.string.queue_now_playing)).assertDoesNotExist()
                capture(f,"outside-no-marker")
                compose.onNodeWithTag("queue-row-first").performClick()
                f.await { f.engine.snapshot.value.isPlaying && f.model.uiState.value.videoId==f.id &&
                    f.model.uiState.value.music!=null && f.model.uiState.value.queueEntryId=="first" }
            }
        }
    }

    @Test fun repeatedVideoIdsMarkOnlyTheActualOccurrence() {
        OfflineWatchFixture("musicTest01").use { f ->
            val first=MusicEntry(MusicKind.SONG,"First occurrence",f.id).queueItem("first")!!
            val repeat=first.copy(title="Second occurrence",entryId="repeat")
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(f.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true)).use {
                f.instrumentation.runOnMainSync { f.model.startPlaylist(listOf(first,repeat)) }
                f.await { f.engine.snapshot.value.isPlaying && f.model.uiState.value.queueEntryId=="first" }
                compose.onNodeWithTag("music-open-queue").performClick()
                val marker=hasAnyDescendant(hasText(f.app.getString(R.string.queue_now_playing)))
                compose.onNodeWithTag("queue-row-first").assert(marker)
                compose.onNodeWithTag("queue-row-repeat").assert(!marker)
                compose.onNodeWithTag("queue-row-repeat").performClick()
                f.await { f.engine.snapshot.value.isPlaying && f.model.uiState.value.queueEntryId=="repeat" }
                compose.onNodeWithTag("music-open-queue").performClick()
                compose.onNodeWithTag("queue-row-first").assert(!marker)
                compose.onNodeWithTag("queue-row-repeat").assert(marker)
                capture(f,"repeat-exact-marker")
            }
        }
    }

    private fun capture(f:OfflineWatchFixture,label:String) {
        val run=InstrumentationRegistry.getArguments().getString("evidenceRun") ?: "unlabelled"
        val bitmap=requireNotNull(f.instrumentation.uiAutomation.takeScreenshot())
        try { File(f.app.filesDir,"queue-binding-$run-$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) } }
        finally { bitmap.recycle() }
    }
}
