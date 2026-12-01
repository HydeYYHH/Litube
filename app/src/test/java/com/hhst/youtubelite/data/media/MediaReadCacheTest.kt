package com.hhst.youtubelite.data.media

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaReadCacheTest {
    @Test fun cancellingAWaiterLeavesTheOwnerAndDispatcherUsable() = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor { task ->
            Thread(task, "cache-cancellation-test").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            withTimeout(2_000) {
                val cache = MediaReadCache()
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val owner = scope.async {
                    cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) {
                        started.complete(Unit)
                        release.await()
                        "ready"
                    }
                }
                started.await()
                val waiter = scope.async {
                    cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) { error("duplicate read") }
                }
                // FIFO marker establishes that the waiter has joined the suspended owner.
                scope.async { Unit }.await()
                waiter.cancelAndJoin()
                assertEquals("dispatcher available", scope.async { "dispatcher available" }.await())
                release.complete(Unit)
                assertEquals("ready", owner.await())
            }
        } finally {
            scope.cancel()
            dispatcher.close()
        }
    }

    @Test fun anActiveWaiterRetriesAfterItsOwnerIsCancelled() = runBlocking {
        withTimeout(2_000) {
            val cache = MediaReadCache()
            val release = CompletableDeferred<Unit>()
            val owner = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) {
                    release.await()
                    "cancelled owner"
                }
            }
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) { "new owner" }
            }
            owner.cancelAndJoin()
            assertEquals("new owner", waiter.await())
            assertEquals("new owner", cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) {
                error("completed retry must be cached")
            })
        }
    }

    @Test fun invalidationSeparatesFlightsAndAnOldOwnerCannotReplaceTheNewCache() = runBlocking {
        for (oldCompletesFirst in listOf(true, false)) {
            withTimeout(2_000) {
                val cache = MediaReadCache()
                val oldRelease = CompletableDeferred<Unit>()
                val freshRelease = CompletableDeferred<Unit>()
                var freshLoads = 0
                val old = async(start = CoroutineStart.UNDISPATCHED) {
                    cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) {
                        oldRelease.await()
                        "before write"
                    }
                }
                val earlierWaiter = async(start = CoroutineStart.UNDISPATCHED) {
                    cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) { error("duplicate old read") }
                }
                cache.invalidateAll()
                val fresh = async(start = CoroutineStart.UNDISPATCHED) {
                    cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) {
                        freshLoads++
                        freshRelease.await()
                        "after write"
                    }
                }
                assertEquals(1, freshLoads)
                if (oldCompletesFirst) {
                    oldRelease.complete(Unit)
                    assertEquals("before write", old.await())
                    freshRelease.complete(Unit)
                } else {
                    freshRelease.complete(Unit)
                    assertEquals("after write", fresh.await())
                    oldRelease.complete(Unit)
                }
                assertEquals("before write", earlierWaiter.await())
                assertEquals("after write", fresh.await())
                old.await()
                assertEquals("after write", cache.getOrLoad<String>(1L, "owner", "feed", 60_000L) {
                    error("fresh value must remain cached")
                })
            }
        }
    }

    @Test fun coalescesConcurrentReadsAndRespectsTtlAndInvalidation() = runBlocking {
        var now = 1_000L
        val cache = MediaReadCache(clock = { now })
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()

        val first = async {
            cache.getOrLoad<String>(1L, "acct:en:US", "playlist:PL1", ttlMs = 15_000L) {
                calls.incrementAndGet()
                gate.await()
                "page-v1"
            }
        }
        val second = async {
            cache.getOrLoad<String>(1L, "acct:en:US", "playlist:PL1", ttlMs = 15_000L) {
                calls.incrementAndGet()
                "should-not-run"
            }
        }
        gate.complete(Unit)
        assertEquals("page-v1", first.await())
        assertEquals("page-v1", second.await())
        assertEquals(1, calls.get())

        assertEquals("page-v1", cache.getOrLoad<String>(1L, "acct:en:US", "playlist:PL1", ttlMs = 15_000L) {
            calls.incrementAndGet(); "page-v2"
        })
        assertEquals(1, calls.get())

        // Different generation isolates cache.
        assertEquals("page-gen2", cache.getOrLoad<String>(2L, "acct:en:US", "playlist:PL1", ttlMs = 15_000L) {
            calls.incrementAndGet(); "page-gen2"
        })
        assertEquals(2, calls.get())

        cache.invalidateAll()
        assertEquals("page-v3", cache.getOrLoad<String>(1L, "acct:en:US", "playlist:PL1", ttlMs = 15_000L) {
            calls.incrementAndGet(); "page-v3"
        })
        assertEquals(3, calls.get())

        now += 20_000L
        assertEquals("page-v4", cache.getOrLoad<String>(1L, "acct:en:US", "playlist:PL1", ttlMs = 15_000L) {
            calls.incrementAndGet(); "page-v4"
        })
        assertEquals(4, calls.get())
    }
}
