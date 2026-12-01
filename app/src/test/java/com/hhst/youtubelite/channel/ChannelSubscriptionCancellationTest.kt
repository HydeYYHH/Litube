package com.hhst.youtubelite.channel

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.channel.data.FixtureChannelRepository
import com.hhst.youtubelite.channel.domain.ChannelAction
import com.hhst.youtubelite.channel.domain.ChannelContent
import com.hhst.youtubelite.channel.domain.ChannelRepository
import com.hhst.youtubelite.channel.presentation.ChannelViewModel
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.MediaVideoActions
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
class ChannelSubscriptionCancellationTest {
    @Before fun setup() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }

    @Test fun anotherScreensSubscriptionWriteReleasesTheChannelButtonWithoutChangingAccounts() = runBlocking {
        val channelId = "UCchannel"
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("""{"status":"STATUS_SUCCEEDED"}""".toResponseBody()).build()
        }.build()
        val account = RequestContext(accountId = "owner", webSession = WebSession("SAPISID=fixture"), generation = 1)
        val actions = MediaVideoActions(MediaClient(http) { account })
        val base = FixtureChannelRepository()
        val opened = FixtureChannelRepository.samplePage(channelId).let { it.copy(profile = it.profile.copy(subscribed = false)) }
        val repository = object : ChannelRepository by base {
            override suspend fun channel(channelId: String) = opened
        }
        val model = ChannelViewModel(repository, SavedStateHandle(), channelId, videoActions = actions)
        model.updateSignedIn(true)
        model.onAction(ChannelAction.Subscribe)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(model.uiState.value.subscribePending)
            // A second screen uses the same production action service and retires the first intent.
            val replacement = async(start = CoroutineStart.UNDISPATCHED) { actions.subscribe(channelId, false) }
            release.countDown()
            replacement.await()
            withTimeout(5_000) { model.uiState.first { !it.subscribePending } }
            assertEquals(false, (model.uiState.value.content as ChannelContent.Ready).page.profile.subscribed)
            assertNull(withTimeoutOrNull(20) { model.actionNotices.first() })

            model.onAction(ChannelAction.Subscribe)
            withTimeout(5_000) { model.uiState.first { !it.subscribePending } }
            assertEquals(true, (model.uiState.value.content as ChannelContent.Ready).page.profile.subscribed)
            assertEquals(3, calls.get())
        } finally {
            release.countDown()
        }
    }
}
