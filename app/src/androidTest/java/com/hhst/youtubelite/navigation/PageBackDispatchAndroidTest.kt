package com.hhst.youtubelite.navigation

import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.channel.domain.ChannelAction
import com.hhst.youtubelite.channel.domain.ChannelOverlay
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.home.domain.HomeAction
import com.hhst.youtubelite.home.domain.HomeOverlay
import com.hhst.youtubelite.library.HistoryActivity
import com.hhst.youtubelite.library.PlaylistsActivity
import com.hhst.youtubelite.library.YouActivity
import com.hhst.youtubelite.library.domain.LibraryAction
import com.hhst.youtubelite.library.domain.LibraryOverlay
import com.hhst.youtubelite.playlist.PlaylistActivity
import com.hhst.youtubelite.playlist.data.FixturePlaylistRepository
import com.hhst.youtubelite.playlist.domain.PlaylistAction
import com.hhst.youtubelite.playlist.domain.PlaylistOverlay
import com.hhst.youtubelite.post.PostDetailActivity
import com.hhst.youtubelite.post.data.FixturePostRepository
import com.hhst.youtubelite.post.domain.PostDetailAction
import com.hhst.youtubelite.post.domain.PostDetailOverlay
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.search.domain.SearchAction
import com.hhst.youtubelite.settings.AdvancedActivity
import com.hhst.youtubelite.subscriptions.SubscriptionsActivity
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsAction
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsOverlay
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class PageBackDispatchAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun ordinaryPagesReleaseSystemBackAndOnlyConsumeTheirOpenTransientUi() {
        // Android 12 introduced the launcher's native back-to-home behavior; earlier systems retain Home's moveTaskToBack compatibility callback.
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        pages().forEach { page ->
            ActivityScenario.launch<ComponentActivity>(page.intent.fixture()).use { host ->
                compose.onNodeWithTag(page.tag).assertIsDisplayed()
                assertCallbacks(host, false, "${page.tag}: ordinary navigation must belong to Android")
                host.onActivity { page.open(it) }
                assertCallbacks(host, true, "${page.tag}: transient UI must consume Back")
                host.onActivity {
                    assertTrue(page.isOpen(it))
                    it.onBackPressedDispatcher.onBackPressed()
                }
                compose.waitForIdle()
                host.onActivity {
                    assertFalse("${page.tag}: closing transient UI must retain the page", it.isFinishing)
                    assertFalse("${page.tag}: Back must close the transient state", page.isOpen(it))
                }
                compose.onNodeWithTag(page.tag).assertIsDisplayed()
                assertCallbacks(host, false, "${page.tag}: closing transient UI must release system Back")
            }
        }
    }

    @Test fun advancedDataSubpageConsumesBackWithoutInstallingAnActivityExitFallback() {
        ActivityScenario.launch<AdvancedActivity>(AdvancedActivity.intent(context)).use { host ->
            compose.onNodeWithTag("advanced-screen").assertIsDisplayed()
            host.onActivity { assertFalse(it.onBackPressedDispatcher.hasEnabledCallbacks()) }
            compose.onNodeWithTag("advanced-row-data").performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("advanced-screen").assertDoesNotExist()
            host.onActivity {
                assertTrue(it.onBackPressedDispatcher.hasEnabledCallbacks())
                it.onBackPressedDispatcher.onBackPressed()
            }
            compose.onNodeWithTag("advanced-screen").assertIsDisplayed()
            host.onActivity {
                assertFalse(it.isFinishing)
                assertFalse(it.onBackPressedDispatcher.hasEnabledCallbacks())
            }
        }
    }

    private fun assertCallbacks(host: ActivityScenario<ComponentActivity>, expected: Boolean, message: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            var actual = !expected
            host.onActivity { actual = it.onBackPressedDispatcher.hasEnabledCallbacks() }
            actual == expected
        }
        host.onActivity {
            if (expected) assertTrue(message, it.onBackPressedDispatcher.hasEnabledCallbacks())
            else assertFalse(message, it.onBackPressedDispatcher.hasEnabledCallbacks())
        }
    }

    private fun Intent.fixture() = putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)

    private data class Page(
        val intent: Intent,
        val tag: String,
        val open: (ComponentActivity) -> Unit,
        val isOpen: (ComponentActivity) -> Boolean,
    )

    private fun pages() = listOf(
        Page(Intent(context, HomeActivity::class.java), "home-screen",
            { (it as HomeActivity).homeViewModel.onAction(HomeAction.OpenSearch) },
            { (it as HomeActivity).homeViewModel.uiState.value.overlay == HomeOverlay.Search }),
        Page(ChannelActivity.intent(context, "blender"), "channel-page",
            { (it as ChannelActivity).channelViewModel.onAction(ChannelAction.OpenFullDescription) },
            { (it as ChannelActivity).channelViewModel.uiState.value.overlay == ChannelOverlay.About }),
        Page(SearchResultsActivity.intent(context, "back test"), "search-results",
            { (it as SearchResultsActivity).searchViewModel.onAction(SearchAction.OpenFilters) },
            { (it as SearchResultsActivity).searchViewModel.uiState.value.filtersOpen }),
        Page(SubscriptionsActivity.intent(context, true), "subscriptions-screen",
            { (it as SubscriptionsActivity).subscriptionsViewModel.onAction(SubscriptionsAction.OpenSearch) },
            { (it as SubscriptionsActivity).subscriptionsViewModel.uiState.value.overlay == SubscriptionsOverlay.Search }),
        Page(YouActivity.intent(context, true), "you-screen",
            { (it as YouActivity).youViewModel.onAction(LibraryAction.OpenSearch) },
            { (it as YouActivity).youViewModel.uiState.value.overlay == LibraryOverlay.Search }),
        Page(HistoryActivity.intent(context), "history-screen",
            { (it as HistoryActivity).historyViewModel.onAction(LibraryAction.OpenSearch) },
            { (it as HistoryActivity).historyViewModel.uiState.value.overlay == LibraryOverlay.Search }),
        Page(PlaylistsActivity.intent(context), "playlists-screen",
            { (it as PlaylistsActivity).collectionViewModel.onAction(LibraryAction.OpenSearch) },
            { (it as PlaylistsActivity).collectionViewModel.uiState.value.overlay == LibraryOverlay.Search }),
        Page(PlaylistActivity.intent(context, FixturePlaylistRepository.MOVIES), "playlist-page",
            { (it as PlaylistActivity).playlistViewModel.onAction(PlaylistAction.OpenSearch) },
            { (it as PlaylistActivity).playlistViewModel.uiState.value.overlay == PlaylistOverlay.Search }),
        Page(PostDetailActivity.intent(context, "blender", FixturePostRepository.HOME_POST_ID), "post-detail-page",
            { (it as PostDetailActivity).postDetailViewModel.onAction(PostDetailAction.OpenMenu) },
            { (it as PostDetailActivity).postDetailViewModel.uiState.value.overlay == PostDetailOverlay.Menu }),
    )
}
