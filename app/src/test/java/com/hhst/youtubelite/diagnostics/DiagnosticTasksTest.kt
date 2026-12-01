package com.hhst.youtubelite.diagnostics

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DiagnosticTasksTest {
    @Test fun unresponsiveProvidersCannotBlockOrGrowTheWorkerPool() {
        val tasks = DiagnosticTasks()
        val release = CountDownLatch(1)
        val started = CountDownLatch(2)
        val calls = AtomicInteger()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val callers = Executors.newFixedThreadPool(2)
        try {
            val occupied = (1..2).map {
                callers.submit<String?> {
                    tasks.call(5_000) {
                        calls.incrementAndGet()
                        val running = active.incrementAndGet()
                        peak.updateAndGet { previous -> maxOf(previous, running) }
                        started.countDown()
                        try {
                            while (release.count > 0) {
                                try { release.await() } catch (_: InterruptedException) { }
                            }
                            "released"
                        } finally { active.decrementAndGet() }
                    }
                }
            }
            assertTrue("Both bounded workers must enter their providers", started.await(2, TimeUnit.SECONDS))
            repeat(10) {
                assertNull(tasks.call(25) {
                    calls.incrementAndGet()
                    val running = active.incrementAndGet()
                    peak.updateAndGet { previous -> maxOf(previous, running) }
                    try {
                        while (release.count > 0) {
                            try { release.await() } catch (_: InterruptedException) { }
                        }
                        "unexpected provider"
                    } finally { active.decrementAndGet() }
                })
            }
            assertEquals("Waiting or rejected calls cannot create more workers", 2, peak.get())
            assertEquals("Expired queued providers must never execute", 2, calls.get())
            release.countDown()
            occupied.forEach { assertEquals("released", it.get(2, TimeUnit.SECONDS)) }
            assertEquals("Cancelled queue entries must stay cancelled after capacity returns", 2, calls.get())
            assertEquals(0, active.get())
        } finally {
            release.countDown()
            callers.shutdownNow()
        }
    }

    @Test fun failuresAndExpiredBudgetsRemainUnknown() {
        val tasks = DiagnosticTasks()
        assertNull(tasks.call(100) { error("unavailable") })
        val expiredCalls = AtomicInteger()
        assertNull(tasks.call(0) { expiredCalls.incrementAndGet(); "unexpected" })
        assertEquals("An expired budget cannot invoke the provider", 0, expiredCalls.get())
        assertEquals("ready", tasks.call(1000) { "ready" })
    }
}
