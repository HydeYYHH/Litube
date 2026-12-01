package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaConfirmationQueueIsolationTest {
    @Test(timeout=15000) fun confirmedLocalPublicationDoesNotQueueBehindUnrelatedTransportWork() = runTest {
        val account=AccountSession(RequestContext(accountId="fixture",generation=7,webSession=WebSession("SAPISID=fixture")))
        val client=MediaClient(OkHttpClient(),account::snapshot)
        val pool=MediaClient::class.java.getDeclaredField("writeWorkers").apply { isAccessible=true }.get(null) as ThreadPoolExecutor
        val responseEntered=CountDownLatch(1);val returnResponse=CountDownLatch(1);val releaseOthers=CountDownLatch(1)
        val workerCount=pool.corePoolSize
        val othersReady=CountDownLatch(workerCount-1);val queuedStarted=CountDownLatch(1);val publications=AtomicInteger()
        val otherScope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val others=mutableListOf<Deferred<Unit>>()
        fun await(latch:CountDownLatch) { assertTrue(latch.await(3,TimeUnit.SECONDS)) }
        fun observe(latch:CountDownLatch) {
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
            while(latch.count>0 && System.nanoTime()<deadline) { runCurrent();Thread.sleep(5) }
            assertEquals("The real worker stage must start while the caller scheduler advances",0L,latch.count)
        }
        val action=async {
            client.desiredStateWrites.setState("video:fixture","rating","LIKE",
                write={ _,_ ->
                    responseEntered.countDown();await(returnResponse)
                    DesiredStateAttempt(ActionReply("STATUS_SUCCEEDED","{}",ActionState.CONFIRMED,200),Unit)
                },observe={ _,_ -> error("An explicit acknowledgement needs no readback") },
                onConfirmed={ publications.incrementAndGet() })
        }
        try {
            runCurrent();observe(responseEntered)
            repeat(workerCount-1) {
                others+=otherScope.async { client.write { _,_ -> othersReady.countDown();await(releaseOthers) } }
            }
            observe(othersReady)
            others+=otherScope.async { client.write { _,_ -> queuedStarted.countDown();await(releaseOthers) } }
            val queuedBy=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
            while(pool.queue.size<1 && System.nanoTime()<queuedBy) Thread.sleep(5)
            assertEquals(1,pool.queue.size)
            returnResponse.countDown();observe(queuedStarted)
            // Workers saturated after ack; resume continuation while keeping that saturation.
            val localBy=System.nanoTime()+TimeUnit.SECONDS.toNanos(2)
            while(!action.isCompleted && System.nanoTime()<localBy) { runCurrent();Thread.sleep(5) }
            assertTrue("Confirmed local publication must not wait for unrelated transport work",action.isCompleted)
            action.await();assertEquals(1,publications.get());assertEquals(workerCount,pool.activeCount)
        } finally {
            returnResponse.countDown();releaseOthers.countDown();action.cancel()
            others.forEach { it.cancel() };otherScope.cancel()
            runCurrent()
        }
    }
}
