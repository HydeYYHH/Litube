package com.hhst.youtubelite.home

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.core.ContentSnapshots
import com.hhst.youtubelite.home.data.FixtureHomeRepository
import com.hhst.youtubelite.home.domain.*
import com.hhst.youtubelite.home.presentation.HomeSnapshotIdentity
import com.hhst.youtubelite.home.presentation.HomeViewModel
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlinx.coroutines.Job

@OptIn(ExperimentalCoroutinesApi::class)
class HomeRefreshDuringCacheTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }

    private fun refreshWhileDiskIsBusy(empty: Boolean) = runTest {
        val directory = Files.createTempDirectory("home-refresh-cache").toFile()
        val store = ContentSnapshots(directory)
        val identity = HomeSnapshotIdentity("visitor")
        val lock = store.lockFor(HomeSnapshotIdentity.KIND, identity.owner, identity.query("All"))
        val locked = CountDownLatch(1); val release = CountDownLatch(1)
        val holder = Thread { synchronized(lock) { locked.countDown(); check(release.await(10, TimeUnit.SECONDS)) } }
        var reads = 0
        val repository = object : HomeRepository {
            override suspend fun loadHome(filter: String, continuation: String?): HomePage {
                reads++
                return if (empty) HomePage(emptyList()) else FixtureHomeRepository.samplePage()
            }
        }
        val vm = HomeViewModel(repository, SavedStateHandle(), snapshots = store)
        holder.start(); assertTrue(locked.await(2, TimeUnit.SECONDS))
        try {
            vm.onAction(HomeAction.Refresh); runCurrent()
            assertEquals(1, reads)
            assertTrue(if (empty) vm.uiState.value.content is HomeContent.Empty else vm.uiState.value.content is HomeContent.Feed)
            vm.onAction(HomeAction.Refresh); runCurrent()
            assertEquals("A visible completed page must accept a new refresh while optional disk work waits", 2, reads)
        } finally {
            release.countDown(); holder.join(2_000)
            val job = HomeViewModel::class.java.getDeclaredField("loadJob").apply { isAccessible = true }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while ((job.get(vm) as? Job)?.isActive == true && System.nanoTime() < deadline) {
                Thread.sleep(10); runCurrent()
            }
            assertFalse((job.get(vm) as? Job)?.isActive == true)
            directory.deleteRecursively()
        }
    }

    @Test fun aVisibleFeedAcceptsRefreshWhileItsSnapshotWriteWaits() = refreshWhileDiskIsBusy(false)
    @Test fun aVisibleEmptyPageAcceptsRefreshWhileItsSnapshotWriteWaits() = refreshWhileDiskIsBusy(true)
}
