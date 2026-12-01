package com.hhst.youtubelite.shorts

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.shorts.domain.ShortDetail
import com.hhst.youtubelite.shorts.domain.ShortItem
import com.hhst.youtubelite.shorts.domain.ShortsContent
import com.hhst.youtubelite.shorts.domain.ShortsPage
import com.hhst.youtubelite.shorts.domain.ShortsUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShortsPlaybackBindingTest {
    @Test fun anActiveFilterWaitsForHydratedProofWhileTheDisabledPathKeepsImmediateSeedPlayback() {
        val rules = KeywordFilterRules(true, listOf("muted"))
        val seed = ShortsUiState(startItemId = "seed", currentItemId = "seed")
        assertEquals("seed", seed.playableItemId(KeywordFilterRules()))
        assertNull(seed.playableItemId(rules))
        val item = ShortItem("seed", "Visible title", "Author", "channel", "", "", "", "")
        val ready = seed.copy(content = ShortsContent.Ready(ShortsPage(listOf(item))))
        assertNull(ready.playableItemId(rules))
        val hydrated = ready.copy(details = mapOf("seed" to ShortDetail(item, description = "Visible description")))
        assertEquals("seed", hydrated.playableItemId(rules))
        assertNull(hydrated.copy(details = mapOf("seed" to ShortDetail(item, description = "Muted subject"))).playableItemId(rules))
        assertNull(hydrated.copy(content = ShortsContent.Ready(ShortsPage(listOf(item.copy(author = "Muted author"))))).playableItemId(rules))
    }
    @Test fun theSeedStartsOnResumeWithoutWaitingForCompositionAndSameItemHydrationDoesNotReopenIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val owner = Host()
        val items = MutableStateFlow<String?>("seed")
        val events = mutableListOf<String>()
        val binding = launch {
            bindShortsPlayback(owner.lifecycle, items, { events += "opened" },
                { events += it }, { events += "stopped" })
        }
        try {
            owner.registry.currentState = Lifecycle.State.STARTED
            runCurrent()
            assertEquals(emptyList<String>(), events)
            owner.registry.currentState = Lifecycle.State.RESUMED
            runCurrent()
            assertEquals(listOf("opened", "seed"), events)
            items.value = "seed"
            runCurrent()
            assertEquals(listOf("opened", "seed"), events)
            items.value = "next"
            runCurrent()
            assertEquals(listOf("opened", "seed", "next"), events)
        } finally {
            owner.registry.currentState = Lifecycle.State.DESTROYED
            runCurrent()
            binding.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun backgroundSelectionWaitsUntilResumeAndDestroyStopsExactlyOnce() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val owner = Host()
        val items = MutableStateFlow<String?>("old")
        val events = mutableListOf<String>()
        val binding = launch {
            bindShortsPlayback(owner.lifecycle, items, { events += "opened" },
                { events += it }, { events += "stopped" })
        }
        try {
            owner.registry.currentState = Lifecycle.State.RESUMED
            runCurrent()
            owner.registry.currentState = Lifecycle.State.STARTED
            runCurrent()
            items.value = "new"
            runCurrent()
            assertEquals(listOf("opened", "old", "stopped"), events)
            owner.registry.currentState = Lifecycle.State.RESUMED
            runCurrent()
            assertEquals(listOf("opened", "old", "stopped", "opened", "new"), events)
            owner.registry.currentState = Lifecycle.State.DESTROYED
            runCurrent()
            assertEquals(listOf("opened", "old", "stopped", "opened", "new", "stopped"), events)
            items.value = "late"
            runCurrent()
            assertEquals(2, events.count { it == "stopped" })
            assertEquals(0, events.count { it == "late" })
        } finally {
            owner.registry.currentState = Lifecycle.State.DESTROYED
            binding.cancel()
            Dispatchers.resetMain()
        }
    }

    private class Host : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }
}
