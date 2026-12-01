package com.hhst.youtubelite.data.media

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.App
import com.hhst.youtubelite.account.SignInActivity
import com.hhst.youtubelite.account.domain.SignInUiState
import com.hhst.youtubelite.account.presentation.SignInViewModel
import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.domain.CommentTarget
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.search.domain.SearchContent
import com.hhst.youtubelite.search.domain.SearchFilters
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class MediaReadAndroidTest {
    @Test fun anonymousContentReadsUseTheCoreAndPreserveIdentities() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("network") == "1")
        val repositories = ContentRepositories(MediaClient(OkHttpClient.Builder().callTimeout(Duration.ofSeconds(40)).build()))
        val searchReader = repositories.search()
        val search = searchReader.search("blender open movie", SearchFilters())
        assertTrue("Search must contain actual videos", search.results.isNotEmpty())
        assertNotNull("Real video artwork must decode", withContext(Dispatchers.IO) {
            YoutubeThumbnail.fetch(search.results.first().artwork)
        })
        val cursor = requireNotNull(search.nextCursor) { "A broad search must expose continuation" }
        val next = searchReader.next("blender open movie", SearchFilters(), cursor)
        assertTrue("Continuation must contain actual videos", next.results.isNotEmpty())
        val id = search.results.first().id
        assertTrue(id.matches(Regex("[A-Za-z0-9_-]{11}")))
        val watch = repositories.watch.watch(id)
        assertEquals(id, watch.video.id)
        assertTrue(watch.video.title.isNotBlank())
        assertFalse(watch.video.channelId.isBlank())
        assertTrue("Watch author must be visible", watch.video.channel.isNotBlank())
        assertTrue("Author artwork must not be a video cover", !watch.video.avatar.isNullOrBlank())
        val channel = repositories.channel().channel(watch.video.channelId)
        assertTrue(channel.profile.name.isNotBlank())
        assertTrue("Channel handle must be preserved", channel.profile.handle.isNotBlank())
        assertTrue("Subscriber count must be preserved", channel.profile.subscribers.isNotBlank())
        val comments = repositories.comments().comments(CommentTarget.Video("aqz-KE-bpKQ"),
            CommentSort.Top, null)
        assertTrue("Public reference video must return actual comments", comments.threads.isNotEmpty())
        assertTrue(comments.threads.all { it.id.isNotBlank() && it.author.displayName.isNotBlank() && it.body.isNotBlank() })
        assertTrue("Comment total must be preserved", comments.total.isNotBlank())
    }
    @Test fun normalEntryUsesNativeHostsAndTheRealRepositoryWithoutStartingPlayback() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("network") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertFalse(ContentSource.fixtures)
        fun hasWebView(view: View): Boolean = view is WebView ||
            (view is ViewGroup && (0 until view.childCount).any { hasWebView(view.getChildAt(it)) })
        ActivityScenario.launch<HomeActivity>(
            Intent(context, HomeActivity::class.java)).use { home ->
            home.onActivity {
                assertFalse(hasWebView(it.window.decorView))
                assertFalse((it.application as App).mediaRuntimeStarted)
            }
            ActivityScenario.launch<SearchResultsActivity>(
                SearchResultsActivity.intent(context, "blender open movie")).use { search ->
                val deadline = SystemClock.elapsedRealtime() + 45_000
                var ready = false
                while (!ready && SystemClock.elapsedRealtime() < deadline) {
                    search.onActivity {
                        ready = it.searchViewModel.uiState.value.content is SearchContent.Results
                    }
                    if (!ready) Thread.sleep(100)
                }
                assertTrue("Real search did not render results", ready)
                search.onActivity {
                    val page = (it.searchViewModel.uiState.value.content as SearchContent.Results).page
                    assertTrue(page.results.isNotEmpty())
                    assertTrue(page.results.all { result -> result.id.matches(Regex("[A-Za-z0-9_-]{11}")) })
                    assertFalse(hasWebView(it.window.decorView))
                    assertFalse((it.application as App).mediaRuntimeStarted)
                }
                instrumentation.waitForIdleSync()
                var artwork: String? = null
                search.onActivity {
                    artwork = (it.searchViewModel.uiState.value.content as SearchContent.Results)
                        .page.results.first().artwork.let { url -> if (url.startsWith("//")) "https:$url" else url }
                }
                val imageDeadline = SystemClock.elapsedRealtime() + 20_000
                while (YoutubeThumbnail.cached(artwork) == null &&
                    SystemClock.elapsedRealtime() < imageDeadline) Thread.sleep(100)
                assertNotNull("The rendered result thumbnail must finish loading", YoutubeThumbnail.cached(artwork))
                instrumentation.waitForIdleSync()
                DeviceEvidence.captureScene("native-search-service")
            }
        }
    }

    @Test fun webSignInWaitsForExplicitAccountConfirmation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("network") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<SignInActivity>(
            Intent(context, SignInActivity::class.java)).use { host ->
            var state: SignInUiState? = null
            val deadline = SystemClock.elapsedRealtime() + 60_000
            while (SystemClock.elapsedRealtime() < deadline) {
                host.onActivity {
                    val model = ViewModelProvider(it)[SignInViewModel::class.java]
                    state = model.uiState.value
                }
                if (state is SignInUiState.Ready ||
                    state is SignInUiState.Error) break
                Thread.sleep(100)
            }
            assertEquals(SignInUiState.Ready, state)
            host.onActivity { assertTrue(it.currentUrl?.startsWith("https://") == true) }
        }
    }

}
