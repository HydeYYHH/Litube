package com.hhst.youtubelite.data.media

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.account.domain.AccountMenuAction
import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.library.data.LibraryScenario
import com.hhst.youtubelite.library.domain.LibraryAction
import com.hhst.youtubelite.library.domain.LibraryContent
import com.hhst.youtubelite.library.domain.LibraryNavigationRequest
import com.hhst.youtubelite.library.presentation.YouViewModel
import com.hhst.youtubelite.playlist.domain.PlaylistAction
import com.hhst.youtubelite.playlist.domain.PlaylistContent
import com.hhst.youtubelite.playlist.domain.PlaylistNavigationRequest
import com.hhst.youtubelite.playlist.presentation.PlaylistViewModel
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryIdentityNavigationTest {
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private val ownerId = "UCaaaaaaaaaaaaaaaaaaaaaa"
    @Before fun setup() { MediaSession.initialize(MemoryAuthStore()); Dispatchers.setMain(Dispatchers.Unconfined) }
    @After fun cleanup() { MediaSession.initialize(MemoryAuthStore()); Dispatchers.resetMain() }

    private fun client(body: String): MediaClient = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request.url.encodedPath
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .body(body.toResponseBody()).build()
    }.build(), MediaSession::freshContext)

    private fun signIn(handle: String?) {
        val rows = """{"accountItem":{"accountId":"brand-page-token","pageIdToken":{"pageId":"brand-page-token"},
          "accountName":{"simpleText":"Account"},"isSelected":true,
          "accountPhoto":{"thumbnails":[{"url":"https://yt3.ggpht.com/account-avatar"}]}
          ${handle?.let { ",\"channelHandle\":{\"simpleText\":\"$it\"}" }.orEmpty()}
        }}"""
        MediaSession.completeSignIn(WebSession("SAPISID=fixture"), object : HttpClient {
            override fun execute(request: HttpRequest) = HttpReply(200, rows)
        })
    }

    private fun playlist(ownerEndpoint: Boolean) = """{
      "header":{"playlistHeaderRenderer":{"title":{"simpleText":"Playlist"},"ownerText":{"simpleText":"Owner"}
        ${if (ownerEndpoint) ",\"ownerEndpoint\":{\"browseEndpoint\":{\"browseId\":\"$ownerId\"}}" else ""}
      }},
      "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
        {"itemSectionRenderer":{"contents":[{"playlistVideoListRenderer":{"contents":[
          {"playlistVideoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Video"},
            "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"}]}}}
        ]}}]}}
      ]}}}}]}}
    }"""

    @Test fun remotePlaylistOwnerOpensTheServerChannelWithoutAnotherReadOrUsingTheVideoCover() = runBlocking {
        val model = PlaylistViewModel(MediaPlaylistRepository(client(playlist(true))), SavedStateHandle(), "PLfixture")
        val state = withTimeout(5_000) { model.uiState.filter { it.content is PlaylistContent.Ready }.first() }
        val summary = (state.content as PlaylistContent.Ready).page.summary
        assertEquals(ownerId, summary.channelId)
        assertEquals("Owner", summary.owner)
        assertNull(summary.ownerAvatar)
        assertTrue(summary.artwork.contains("i.ytimg.com"))
        model.onAction(PlaylistAction.OpenOwner)
        assertEquals(PlaylistNavigationRequest.Channel(ownerId), model.navigationRequests.first())
        assertEquals(listOf("/youtubei/v1/browse"), requests.toList())
    }

    @Test fun ownerWithoutAnEndpointCannotEmitAnEmptyChannelNavigation() = runBlocking {
        val model = PlaylistViewModel(MediaPlaylistRepository(client(playlist(false))), SavedStateHandle(), "PLfixture")
        withTimeout(5_000) { model.uiState.filter { it.content is PlaylistContent.Ready }.first() }
        model.onAction(PlaylistAction.OpenOwner)
        assertNull(withTimeoutOrNull(30) { model.navigationRequests.first() })
        assertEquals(1, requests.size)
    }

    @Test fun verifiedAccountHandleOpensItsNativeChannelAndNeverUsesTheDelegationToken() = runBlocking {
        signIn("@account")
        val model = YouViewModel(MediaLibraryRepository(client("{}")), SavedStateHandle(), LibraryScenario.Content, true)
        val state = withTimeout(5_000) { model.uiState.filter { it.content is LibraryContent.Ready }.first() }
        val profile = (state.content as LibraryContent.Ready).page.account
        assertEquals("@account", profile.handle)
        assertEquals("@account", profile.channelId)
        model.onAction(LibraryAction.AccountSelected(AccountMenuAction.ViewChannel))
        assertEquals(LibraryNavigationRequest.Channel("@account"), model.navigationRequests.first())
        assertFalse(requests.any { "accounts_list" in it || "resolve_url" in it })
    }

    @Test fun accountWithoutAServerChannelHandleCannotOpenItsDelegationTokenAsAChannel() = runBlocking {
        signIn(null)
        val model = YouViewModel(MediaLibraryRepository(client("{}")), SavedStateHandle(), LibraryScenario.Content, true)
        val state = withTimeout(5_000) { model.uiState.filter { it.content is LibraryContent.Ready }.first() }
        assertEquals("", (state.content as LibraryContent.Ready).page.account.channelId)
        model.onAction(LibraryAction.AccountSelected(AccountMenuAction.ViewChannel))
        assertNull(withTimeoutOrNull(30) { model.navigationRequests.first() })
    }

    @Test fun savingAnAnonymousPublicPlaylistUsesTheExistingSignInNoticeWithoutPretendingToSave() = runBlocking {
        val transport = client(playlist(true))
        val local = LocalLibraryStore(MemoryAuthStore())
        val before = local.playlists()
        val model = PlaylistViewModel(MediaPlaylistRepository(transport, local), SavedStateHandle(), "PLfixture",
            saveRepository = MediaSaveRepository(transport, local))
        withTimeout(5_000) { model.uiState.filter { it.content is PlaylistContent.Ready }.first() }
        model.onAction(PlaylistAction.Save)
        assertEquals(AppNotice.SignIn, withTimeout(5_000) { model.actionNotices.first() })
        assertEquals(before, local.playlists())
        assertEquals(listOf("/youtubei/v1/browse"), requests.toList())
    }
}
