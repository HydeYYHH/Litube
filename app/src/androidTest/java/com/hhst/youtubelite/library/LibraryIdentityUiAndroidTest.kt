package com.hhst.youtubelite.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.account.presentation.AccountMenuHeader
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.hhst.youtubelite.data.media.PreferencesAuthStore
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.library.domain.AccountProfile
import com.hhst.youtubelite.library.domain.LibraryContent
import com.hhst.youtubelite.library.domain.YouPage
import com.hhst.youtubelite.playlist.data.FixturePlaylistRepository
import com.hhst.youtubelite.playlist.domain.PlaylistAction
import com.hhst.youtubelite.playlist.domain.PlaylistContent
import com.hhst.youtubelite.playlist.domain.PlaylistPage
import com.hhst.youtubelite.playlist.domain.PlaylistUiState
import com.hhst.youtubelite.playlist.presentation.PlaylistScreen
import com.hhst.youtubelite.ui.components.VerifiedAccountAvatar
import com.hhst.youtubelite.ui.components.navigationAvatar
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.AppTheme
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class LibraryIdentityUiAndroidTest {
    @get:Rule val compose = createComposeRule()
    @Before fun setup() { MediaSession.initialize(MemoryAuthStore()) }
    @After fun cleanup() {
        MediaSession.initialize(PreferencesAuthStore(InstrumentationRegistry.getInstrumentation().targetContext)) {
            GlobalContext.get().get<ExtensionManager>().isEnabled(PreferenceKeys.PRIVATE_BROWSING)
        }
    }

    @Test fun anAccountHeaderWithoutAServerDestinationIsDisabledAndARealHandleRemainsClickable() {
        var account by mutableStateOf(AccountProfile("Account", "", "", ""))
        var clicks = 0
        compose.setContent { AppTheme { AccountMenuHeader(account) { clicks++ } } }
        compose.onNodeWithTag("account-menu-header").assertIsNotEnabled()
        compose.runOnIdle { account = account.copy(handle = "@account", channelId = "@account") }
        compose.onNodeWithTag("account-menu-header").performClick()
        assertEquals(1, clicks)
    }

    @Test fun aPlaylistOwnerWithoutAServerDestinationIsDisabledAndARealOwnerRemainsClickable() {
        val summary = FixturePlaylistRepository.summaries().first().copy(channelId = "")
        val page = PlaylistPage(summary, "", emptyList())
        var state by mutableStateOf(PlaylistUiState(summary.id, content = PlaylistContent.Ready(page)))
        val actions = mutableListOf<PlaylistAction>()
        compose.setContent {
            AppTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                    Box(Modifier.requiredSize(390.dp, 844.dp)) { PlaylistScreen(state, actions::add, {}) }
                }
            }
        }
        compose.onNodeWithTag("playlist-owner").assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(content = PlaylistContent.Ready(page.copy(summary = summary.copy(channelId = "UCaaaaaaaaaaaaaaaaaaaaaa")))) }
        compose.onNodeWithTag("playlist-owner").performClick()
        assertEquals(listOf(PlaylistAction.OpenOwner), actions)
    }

    @Test fun theVerifiedNavigationAvatarSurvivesPageLoadingFailureAndRecreationWithoutCrossingAnIdentityChange() {
        val rows = """{"items":[{"accountItem":{"accountId":"owner","isSelected":true,
          "accountPhoto":{"thumbnails":[{"url":"https://yt3.ggpht.com/owner"}]}}},
          {"accountItem":{"accountId":"other","isSelected":false}}]}"""
        MediaSession.completeSignIn(WebSession("SAPISID=fixture"), object : HttpClient {
            override fun execute(request: HttpRequest) = HttpReply(200, rows)
        })
        var content by mutableStateOf<LibraryContent>(LibraryContent.Ready(YouPage(
            AccountProfile("Account", "@owner", "stale-page-avatar", "@owner"), emptyList(), emptyList())))
        var recreation by mutableStateOf(0)
        compose.setContent {
            AppTheme {
                key(recreation) {
                    VerifiedAccountAvatar(enabled = true) {
                        val fallback = (content as? LibraryContent.Ready)?.page?.account?.avatar
                        AppText(navigationAvatar(fallback).orEmpty(), Modifier.testTag("navigation-avatar-source"))
                    }
                }
            }
        }
        fun expectOwner() = compose.onNodeWithTag("navigation-avatar-source").assertTextEquals("https://yt3.ggpht.com/owner")
        expectOwner()
        compose.runOnIdle { content = LibraryContent.Loading }
        expectOwner()
        compose.runOnIdle { content = LibraryContent.Failed; recreation++ }
        expectOwner()
        compose.runOnIdle {
            content = LibraryContent.Ready(YouPage(AccountProfile("Old account", "@owner", "stale-page-avatar", "@owner"), emptyList(), emptyList()))
            MediaSession.selectAccount("other")
        }
        compose.onNodeWithTag("navigation-avatar-source").assertTextEquals("")
        compose.runOnIdle { MediaSession.selectAccount("owner") }
        expectOwner()
        compose.runOnIdle { MediaSession.setAnonymousMode(true) }
        compose.onNodeWithTag("navigation-avatar-source").assertTextEquals("")
        compose.runOnIdle { MediaSession.setAnonymousMode(false) }
        expectOwner()
        compose.runOnIdle { MediaSession.signOut() }
        compose.onNodeWithTag("navigation-avatar-source").assertTextEquals("")
    }
}
