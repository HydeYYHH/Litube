@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.hhst.youtubelite.R
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.music.presentation.MusicEntryMenu
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import com.hhst.youtubelite.ui.ActivityMediaActionExecutor
import com.hhst.youtubelite.ui.MediaActionItem
import com.hhst.youtubelite.ui.theme.AppTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import androidx.test.platform.app.InstrumentationRegistry

/** Use the actual production menu and action executor while audio keeps playing. */
class QueueMenuActionsAndroidTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()

    @Test fun playNextInsertsAfterCurrentAndAddToQueueAppendsWithoutInterruptingPlayback() {
        OfflineWatchFixture("musicTest01").use { f ->
            val first=MusicEntry(MusicKind.SONG,"First song",f.id)
            val tail=MusicEntry(MusicKind.SONG,"Existing tail","musicTest02")
            val next=MusicEntry(MusicKind.SONG,"Next song","musicTest03")
            val end=MusicEntry(MusicKind.SONG,"End song","musicTest04")
            val shown=mutableStateOf<MusicEntry?>(null)
            val executor=ActivityMediaActionExecutor(compose.activity)
            compose.setContent {
                AppTheme { shown.value?.let { entry ->
                    MusicEntryMenu(entry,onDismiss={ shown.value=null },onPlay={ fail("Unexpected play") },
                        onRadio={ fail("Unexpected radio") },onSave={ fail("Unexpected save") },
                        onMedia={ action -> executor.execute(MediaActionItem(entry.videoId!!,entry.title,music=entry.queueItem()!!.music),action) },
                        onBrowse={ fail("Unexpected browse") },onCommand={ fail("Unexpected command") })
                } }
            }
            f.instrumentation.runOnMainSync {
                f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY,true)
                f.model.startPlaylist(listOf(first.queueItem("first")!!,tail.queueItem("tail")!!))
            }
            f.await { f.engine.snapshot.value.isPlaying && f.model.uiState.value.queueEntryId=="first" }
            val prepares=f.engine.mediaPrepareCount
            val queue=GlobalContext.get().get<QueueRepository>()
            fun titles()=queue.state.value.items.map { it.title }
            fun choose(entry:MusicEntry,label:Int) {
                compose.runOnIdle { shown.value=entry }
                compose.onNodeWithText(f.app.getString(R.string.music_play_next)).assertIsDisplayed()
                compose.onNodeWithText(f.app.getString(R.string.add_to_queue)).assertIsDisplayed()
                if(entry==next) {
                    val run=InstrumentationRegistry.getArguments().getString("evidenceRun") ?: "unlabelled"
                    val bitmap=requireNotNull(f.instrumentation.uiAutomation.takeScreenshot())
                    try { File(f.app.filesDir,"queue-menu-$run-distinct-actions.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) } }
                    finally { bitmap.recycle() }
                }
                compose.onNodeWithText(f.app.getString(label)).performClick()
                compose.waitForIdle()
                assertEquals(f.id,f.engine.snapshot.value.videoId)
                assertEquals("first",f.model.uiState.value.queueEntryId)
                assertEquals("Queue edits must not reprepare current audio",prepares,f.engine.mediaPrepareCount)
            }
            choose(next,R.string.music_play_next)
            assertEquals(listOf("First song","Next song","Existing tail"),titles())
            choose(end,R.string.add_to_queue)
            assertEquals(listOf("First song","Next song","Existing tail","End song"),titles())
            choose(end,R.string.add_to_queue)
            choose(first,R.string.music_play_next)
            assertEquals("Existing/current choices must not silently duplicate or move entries",
                listOf("First song","Next song","Existing tail","End song"),titles())
        }
    }
}
