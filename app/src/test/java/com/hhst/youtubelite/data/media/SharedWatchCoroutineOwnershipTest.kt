package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Actual repository and bounded client, controlled owner latency; not an online measurement. */
class SharedWatchCoroutineOwnershipTest {
    @Test fun joiningWatchLeavesAReadWorkerForUnrelatedForegroundWork() {
        val row = SharedWatchCoroutineFixture.run(true, false)
        assertTrue("An equivalent Watch join must suspend outside bounded read workers", row.beforeRelease)
        assertEquals(1, row.watchLoads)
        assertEquals(7, row.calls)
    }

    @Test fun cancellingAJoinLeavesItsSeparateOwnerAlive() = runBlocking {
        val f = SharedWatchCoroutineFixture.Fixture()
        val owner = f.owner()
        try {
            check(f.started.await(3, TimeUnit.SECONDS))
            val joiner = async { f.repository.watch("abcdefghijk") }
            check(withContext(Dispatchers.IO) { f.details.await(3, TimeUnit.SECONDS) })
            joiner.cancelAndJoin()
            f.release.countDown()
            assertEquals("Shared title", withContext(Dispatchers.IO) { owner.get(3, TimeUnit.SECONDS).title })
            assertEquals("Shared title", f.repository.watch("abcdefghijk").video.title)
            assertEquals(1, f.loads.get())
        } finally { f.close() }
    }

    @Test fun changedGenerationCannotReturnTheJoinedOldPage() = runBlocking {
        val f = SharedWatchCoroutineFixture.Fixture()
        val owner = f.owner()
        try {
            check(f.started.await(3, TimeUnit.SECONDS))
            val joiner = async { runCatching { f.repository.watch("abcdefghijk") } }
            check(withContext(Dispatchers.IO) { f.details.await(3, TimeUnit.SECONDS) })
            f.generation.incrementAndGet()
            f.release.countDown()
            withContext(Dispatchers.IO) { owner.get(3, TimeUnit.SECONDS) }
            val error = joiner.await().exceptionOrNull()
            assertTrue(error is MediaException)
            assertEquals("session_changed", (error as MediaException).failure.code)
            assertEquals(1, f.loads.get())
        } finally { f.close() }
    }

    @Test fun failedJoinedOwnerInterruptsPendingDetails() = runBlocking {
        val f = SharedWatchCoroutineFixture.Fixture(fail = true, holdDetails = true)
        val owner = f.owner()
        try {
            check(f.started.await(3, TimeUnit.SECONDS))
            val joiner = async { runCatching { f.repository.watch("abcdefghijk") } }
            check(withContext(Dispatchers.IO) { f.details.await(3, TimeUnit.SECONDS) })
            f.release.countDown()
            assertTrue(joiner.await().exceptionOrNull() is MediaException)
            assertTrue(withContext(Dispatchers.IO) { f.interrupted.await(3, TimeUnit.SECONDS) })
            assertTrue(runCatching { withContext(Dispatchers.IO) { owner.get(3, TimeUnit.SECONDS) } }.isFailure)
        } finally { f.close() }
    }
}

private object SharedWatchCoroutineFixture {
    data class Row(val foregroundMs: Double, val watchMs: Double, val writeMs: Double,
        val beforeRelease: Boolean, val watchLoads: Int, val calls: Int, val responseBytes: Int)

    class Fixture(val fail: Boolean = false, val holdDetails: Boolean = false) : AutoCloseable {
        val generation = AtomicLong(7)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val details = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val slowStarted = CountDownLatch(3)
        val slowRelease = CountDownLatch(1)
        val loads = AtomicInteger()
        val calls = AtomicInteger()
        val bytes = AtomicInteger()
        val owners = Executors.newSingleThreadExecutor()
        val timer = Executors.newSingleThreadScheduledExecutor()
        val shared = SharedWatchReads()
        val body = """{"videoDetails":{"videoId":"abcdefghijk","title":"Shared title","author":"Author","channelId":"UCauthor"}}"""
        val context get() = RequestContext(visitor = "probe-visitor", generation = generation.get())
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            if (path.endsWith("/player")) {
                details.countDown()
                if (holdDetails) try { Thread.sleep(10_000) } catch (e: InterruptedException) {
                    interrupted.countDown(); throw IOException(e)
                }
            }
            if (path.startsWith("/slow")) {
                slowStarted.countDown(); check(slowRelease.await(10, TimeUnit.SECONDS))
            }
            val reply = if (path.endsWith("/player")) body else "{}"
            calls.incrementAndGet(); bytes.addAndGet(reply.toByteArray().size)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply.toResponseBody("application/json".toMediaType())).build()
        }.build()) { context }
        val repository = MediaWatchRepository(client, shared)

        fun owner(): Future<WatchPage> = owners.submit<WatchPage> {
            shared.read("abcdefghijk", context, object : HttpClient {
                override fun execute(request: HttpRequest): HttpReply {
                    loads.incrementAndGet(); calls.incrementAndGet(); bytes.addAndGet(body.toByteArray().size)
                    started.countDown(); check(release.await(10, TimeUnit.SECONDS))
                    return HttpReply(if (fail) 400 else 200, if (fail) "{}" else body)
                }
            }, false) { id, ctx, transport -> loadWatch(id, ctx, http = transport) }.requireValue()
        }

        override fun close() {
            release.countDown(); slowRelease.countDown()
            timer.shutdownNow(); owners.shutdownNow()
            check(owners.awaitTermination(3, TimeUnit.SECONDS))
            check(timer.awaitTermination(3, TimeUnit.SECONDS))
        }
    }

    fun run(congested: Boolean, autoRelease: Boolean = true): Row = runBlocking {
        val f = Fixture(); val owner = f.owner()
        try {
            check(f.started.await(3, TimeUnit.SECONDS))
            val watchStart = System.nanoTime()
            val watch = async { f.repository.watch("abcdefghijk") }
            check(withContext(Dispatchers.IO) { f.details.await(3, TimeUnit.SECONDS) })
            val slow = if (congested) (0..2).map { id -> async {
                f.client.read { _, http -> http.execute(HttpRequest(method="GET", url="https://fixture.invalid/slow$id")) }
            } } else emptyList()
            if (congested) check(withContext(Dispatchers.IO) { f.slowStarted.await(3, TimeUnit.SECONDS) })
            val start = System.nanoTime()
            val write = async {
                val at = System.nanoTime()
                f.client.write { _, http -> http.execute(HttpRequest(method="POST", url="https://fixture.invalid/write", body="{}")) }
                (System.nanoTime()-at)/1e6
            }
            if (autoRelease) f.timer.schedule({ f.slowRelease.countDown(); f.release.countDown() },350,TimeUnit.MILLISECONDS)
            val foreground = async {
                f.client.read { _, http -> http.execute(HttpRequest(method="GET", url="https://fixture.invalid/foreground")) }
                (System.nanoTime()-start)/1e6
            }
            val before = if (autoRelease) null else withTimeoutOrNull(1500) { foreground.await(); true } ?: false
            if (!autoRelease) { f.slowRelease.countDown(); f.release.countDown() }
            val foregroundMs = foreground.await()
            assertEquals("Shared title",watch.await().video.title)
            val watchMs = (System.nanoTime()-watchStart)/1e6
            val writeMs = write.await()
            slow.awaitAll(); withContext(Dispatchers.IO) { owner.get(3,TimeUnit.SECONDS) }
            Row(foregroundMs,watchMs,writeMs,before ?: (foregroundMs<300),f.loads.get(),f.calls.get(),f.bytes.get())
        } finally { f.close() }
    }

}

class SharedWatchPublishPriorityTest {
    @Test fun anAlreadyJoinedWatchPublishesBeforeLaterLongReadsFinish() = runBlocking {
        val f=SharedWatchCoroutineFixture.Fixture()
        val owner=f.owner()
        try {
            check(f.started.await(3,TimeUnit.SECONDS))
            val watch=async { f.repository.watch("abcdefghijk") }
            check(withContext(Dispatchers.IO) { f.details.await(3,TimeUnit.SECONDS) })
            val later=(0..3).map { id -> async {
                f.client.read { _,http -> http.execute(HttpRequest(method="GET",url="https://fixture.invalid/slow$id")) }
            } }
            check(withContext(Dispatchers.IO) { f.slowStarted.await(3,TimeUnit.SECONDS) })
            val pool=MediaClient::class.java.getDeclaredField("readWorkers").apply { isAccessible=true }.get(null) as ThreadPoolExecutor
            withTimeout(3_000) { while(pool.activeCount<4) delay(1) }
            f.release.countDown()
            assertEquals("Shared title",withContext(Dispatchers.IO) { owner.get(3,TimeUnit.SECONDS).title })
            val beforeRelease=withTimeoutOrNull(1_000) { watch.await();true } ?: false
            f.slowRelease.countDown()
            assertEquals("Shared title",watch.await().video.title)
            later.awaitAll()
            assertEquals(6, f.calls.get())
            assertEquals(1,f.loads.get())
            assertTrue("A finished shared Watch must not queue validation behind later long reads",beforeRelease)
        } finally { f.close() }
    }
}
