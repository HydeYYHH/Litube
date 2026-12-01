package com.hhst.youtubelite.watch

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.hhst.youtubelite.data.media.MediaAvatarDirectory
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.watch.data.FixtureWatchRepository
import com.hhst.youtubelite.watch.domain.*
import com.hhst.youtubelite.watch.presentation.WatchViewModel
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchOptionalReadsTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }

    private fun repository(reads: MutableList<String>) = object : WatchRepository {
        override suspend fun watch(videoId: String): WatchPage {
            reads += videoId
            return FixtureWatchRepository.samplePage(videoId)
        }
    }

    @Test fun foregroundPageStartsWhileOptionalCountsRemainDeferred() = runTest {
        val pages = mutableListOf<String>()
        val counts = mutableListOf<String>()
        val vm = WatchViewModel(repository(pages), SavedStateHandle(), "first", loadOnStart = false,
            voteRepository = VoteCountRepository { counts += it; VoteCounts(10, 2) }, deferOptionalReads = true)
        vm.refreshVoteCounts(true, true)
        runCurrent()
        assertTrue(pages.isEmpty())
        vm.startLoading()
        runCurrent()
        assertEquals(listOf("first"), pages)
        assertTrue(vm.uiState.value.content is WatchContent.Ready)
        assertTrue(counts.isEmpty())
        vm.allowOptionalReads("first")
        vm.allowOptionalReads("first")
        runCurrent()
        assertEquals(listOf("first"), counts)
    }

    @Test fun switchingVideoRestartsOnlyItsOptionalGateAndRejectsALateRelease() = runTest {
        val pages = mutableListOf<String>()
        val counts = mutableListOf<String>()
        val vm = WatchViewModel(repository(pages), SavedStateHandle(), "first",
            voteRepository = VoteCountRepository { counts += it; VoteCounts(10, 2) }, deferOptionalReads = true)
        vm.refreshVoteCounts(true, true)
        vm.allowOptionalReads("first")
        runCurrent()
        assertEquals(listOf("first"), counts)
        vm.selectVideo("second")
        runCurrent()
        assertEquals(listOf("first", "second"), pages)
        assertEquals(listOf("first"), counts)
        vm.allowOptionalReads("first")
        runCurrent()
        assertEquals(listOf("first"), counts)
        vm.allowOptionalReads("second")
        runCurrent()
        assertEquals(listOf("first", "second"), counts)
    }

    @Test fun preferenceChangesDuringTheGateUseOnlyTheLatestVisibility() = runTest {
        val pages = mutableListOf<String>()
        var countReads = 0
        val vm = WatchViewModel(repository(pages), SavedStateHandle(), "first",
            voteRepository = VoteCountRepository { countReads++; VoteCounts(10, 2) }, deferOptionalReads = true)
        vm.refreshVoteCounts(true, true)
        vm.refreshVoteCounts(false, false)
        vm.allowOptionalReads("first")
        runCurrent()
        assertEquals(0, countReads)
        vm.refreshVoteCounts(true, false)
        runCurrent()
        assertEquals(1, countReads)
        val video = (vm.uiState.value.content as WatchContent.Ready).page.video
        assertEquals("10", video.likeCount)
        assertNull(video.dislikeCount)
    }

    @Test fun avatarRepairCannotStartBeforeTheHostReleasesOptionalReads() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val calls = AtomicInteger()
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"header":{"musicVisualHeaderRenderer":{"foregroundThumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3.ggpht.com/avatar"}]}}}}}}""".toResponseBody()).build()
        }.build())
        val directory = MediaAvatarDirectory(client)
        val store = ViewModelStore()
        try {
            val base = FixtureWatchRepository.samplePage("first")
            val page = base.copy(video = base.video.copy(channelId = "UCabc", avatar = ""),
                related = base.related.take(2).map { it.copy(channelId = "UCabc", avatar = "") })
            val vm = WatchViewModel(object : WatchRepository { override suspend fun watch(videoId: String) = page },
                SavedStateHandle(), "first", avatars = directory, deferOptionalReads = true)
            store.put("watch", vm)
            assertTrue(vm.uiState.value.content is WatchContent.Ready)
            assertEquals(0, calls.get())
            vm.allowOptionalReads("first")
            withTimeout(5_000) { vm.uiState.first { state ->
                (state.content as? WatchContent.Ready)?.page?.video?.avatar == "https://yt3.ggpht.com/avatar"
            } }
            assertEquals(1, calls.get())
        } finally {
            store.clear()
            directory.dispose()
        }
    }
}
