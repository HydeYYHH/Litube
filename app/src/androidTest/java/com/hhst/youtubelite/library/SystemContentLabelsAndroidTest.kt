package com.hhst.youtubelite.library

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.LocalLibraryStore
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.hhst.youtubelite.library.domain.AccountProfile
import com.hhst.youtubelite.library.domain.HistoryEntry
import com.hhst.youtubelite.playlist.presentation.PlaylistCover
import com.hhst.youtubelite.saves.presentation.SaveSheetLive
import com.hhst.youtubelite.saves.presentation.SaveToPlaylistSheet
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.AppTheme
import com.hhst.youtubelite.ui.design.handleLabel
import com.hhst.youtubelite.ui.design.nameLabel
import com.hhst.youtubelite.ui.design.ownerLabel
import com.hhst.youtubelite.ui.design.titleLabel
import com.hhst.youtubelite.ui.design.viewCountLabel
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SystemContentLabelsAndroidTest {
    @get:Rule val compose = createComposeRule()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun localized(locale: Locale): Context = target.createConfigurationContext(
        Configuration(target.resources.configuration).apply { setLocale(locale) })
    private fun entry() = HistoryEntry("video", "video", "Video", "Author", "channel", "", "1:00", section = "")

    @Test fun resourceChangesTranslateOnlySystemLabelsAndKeepTheRawCountAndUserTitle() {
        val storage = MemoryAuthStore()
        val local = LocalLibraryStore(storage)
        val custom = local.create("Watch later", "User description", entry())
        local.setContaining(LocalLibraryStore.WATCH_LATER, entry(), true)
        val system = requireNotNull(local.playlist(LocalLibraryStore.WATCH_LATER)).summary
        val user = requireNotNull(local.playlist(custom.id)).summary
        val saved = storage.values.toMap()
        var locale by mutableStateOf(Locale.GERMANY)
        compose.setContent {
            val context = remember(locale) { localized(locale) }
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
                AppTheme {
                    Column {
                        AppText(system.titleLabel(), Modifier.testTag("system-title"))
                        AppText(user.titleLabel(), Modifier.testTag("user-title"))
                        AppText(user.ownerLabel(), Modifier.testTag("device-owner"))
                        AppText(AccountProfile("", "", "", "", local = true).nameLabel(), Modifier.testTag("device-name"))
                        AppText(AccountProfile("", "", "", "", local = true).handleLabel(), Modifier.testTag("device-description"))
                        AppText(viewCountLabel("", 2_726_356_813L), Modifier.testTag("numeric-views"))
                        AppText(viewCountLabel("server-display", 1), Modifier.testTag("server-views"))
                        AppText(viewCountLabel("", null), Modifier.testTag("unknown-views"))
                        PlaylistCover(system, Modifier.size(160.dp, 90.dp), {})
                    }
                }
            }
        }
        fun verify(current: Locale, number: String) {
            val resources = localized(current).resources
            val title = resources.getString(R.string.ui_watch_later)
            val owner = resources.getString(R.string.ui_on_this_device)
            compose.onNodeWithTag("system-title").assertTextEquals(title)
            compose.onNodeWithTag("user-title").assertTextEquals("Watch later")
            compose.onNodeWithTag("device-owner").assertTextEquals(owner)
            compose.onNodeWithTag("device-name").assertTextEquals(owner)
            compose.onNodeWithTag("device-description").assertTextEquals(
                resources.getString(R.string.download_history) + " • " + resources.getString(R.string.ui_playlists))
            compose.onNodeWithTag("numeric-views").assertTextEquals(resources.getQuantityString(R.plurals.ui_view_count, 356_813, number))
            compose.onNodeWithTag("server-views").assertTextEquals("server-display")
            compose.onNodeWithTag("unknown-views").assertTextEquals("")
            compose.onNodeWithTag("playlist-cover-${system.id}").assertContentDescriptionEquals(
                "$title, " + resources.getQuantityString(R.plurals.ui_video_count, 1, "1"))
        }
        verify(Locale.GERMANY, "2.726.356.813")
        compose.runOnIdle { locale = Locale.SIMPLIFIED_CHINESE }
        verify(Locale.SIMPLIFIED_CHINESE, "2,726,356,813")
        assertEquals(saved, storage.values)
    }

    @Test fun theNativeSaveSheetTranslatesTheSystemChoiceAndPreservesAnIdenticallyNamedUserChoice() {
        val local = LocalLibraryStore(MemoryAuthStore())
        local.create("Watch later", "", entry())
        local.setContaining(LocalLibraryStore.WATCH_LATER, entry(), true)
        val context = localized(Locale.GERMANY)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
                AppTheme { SaveToPlaylistSheet(emptyList(), {}, {}, {}, SaveSheetLive(local.choices("video"), false, false, {}, {})) }
            }
        }
        compose.onNodeWithText(context.getString(R.string.ui_watch_later)).assertIsDisplayed()
        compose.onNodeWithText("Watch later").assertIsDisplayed()
    }
}
