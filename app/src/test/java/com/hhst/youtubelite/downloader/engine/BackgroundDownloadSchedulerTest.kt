package com.hhst.youtubelite.downloader.engine

import com.hhst.youtubelite.downloader.core.DownloadStatus
import com.hhst.youtubelite.downloader.core.SeqIdFactory
import com.hhst.youtubelite.downloader.core.DownloadTarget
import com.hhst.youtubelite.downloader.core.BatchSnapshot
import com.hhst.youtubelite.downloader.core.BatchSource
import com.hhst.youtubelite.downloader.core.BatchSelection
import com.hhst.youtubelite.downloader.core.DownloadCoordinator
import com.hhst.youtubelite.downloader.core.request
import com.hhst.youtubelite.downloader.data.InMemoryDownloadRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FakeWorkEnqueuePort : WorkEnqueuePort {
    val enqueued = mutableListOf<UniqueWorkRequest>()
    val states = mutableMapOf<String, WorkSnapshot>()

    override fun enqueueUnique(request: UniqueWorkRequest): EnqueueOutcome {
        val existing = states[request.uniqueName]
        if (existing?.active == true && !request.replace) {
            return EnqueueOutcome.ALREADY_PRESENT
        }
        enqueued += request
        states[request.uniqueName] = WorkSnapshot(active = true, kind = request.kind)
        return if (existing?.active == true) EnqueueOutcome.REPLACED else EnqueueOutcome.CREATED
    }

    override fun cancelUnique(name: String) {
        states[name] = WorkSnapshot(active = false, kind = states[name]?.kind ?: DownloadWorkKind.TRANSFER)
    }

    override fun state(name: String): WorkSnapshot? = states[name]
}

internal class FakeUidtJobPort : UidtJobPort {
    val registered = mutableListOf<UidtJobRequest>()
    val active = mutableSetOf<Int>()
    val restoredIds = mutableSetOf<Int>()
    var rejectRegistration = false

    override fun register(request: UidtJobRequest, legalUserInteraction: Boolean): UidtRegisterResult {
        if (!legalUserInteraction || rejectRegistration) return UidtRegisterResult.RejectedNoUserInteraction
        if (request.jobId in restoredIds || request.jobId in active) {
            active += request.jobId
            return UidtRegisterResult.Restored(request.jobId)
        }
        registered += request
        active += request.jobId
        return UidtRegisterResult.Created(request.jobId)
    }

    override fun cancel(jobId: Int) {
        active.remove(jobId)
    }

    override fun isActive(jobId: Int): Boolean = jobId in active
}

internal class SchedulerHarness(
    sdk: Int,
    legal: Boolean = true,
) {
    val repo = InMemoryDownloadRepository()
    val work = FakeWorkEnqueuePort()
    val uidt = FakeUidtJobPort()
    val notifications = RecordingNotificationPort()
    lateinit var wired: DownloadCoordinator
    val scheduler = BackgroundDownloadScheduler(
        repository = repo,
        coordinator = { wired },
        work = work,
        uidt = uidt,
        notifications = notifications,
        sdk = { sdk },
        legalUserInteraction = legal,
    )

    init {
        wired = DownloadCoordinator(
            repository = repo,
            scheduler = scheduler,
            ids = SeqIdFactory(),
            clock = { 1_000L },
        )
    }
}

class BackgroundDownloadSchedulerTest {

    @Test
    fun rejectedUidtFallsBackToExecutableWork() = runTest {
        val harness = SchedulerHarness(sdk = 34)
        harness.uidt.rejectRegistration = true
        val result = harness.wired.enqueue(request("a"), "rejected")
        val work = harness.work.enqueued.single()
        assertEquals(result.batchId, work.batchId)
        assertEquals(DownloadWorkKind.TRANSFER, work.kind)
        assertTrue(harness.uidt.active.isEmpty())
        val record = harness.repo.transact { scheduleForTask(result.created.single().taskId) }
        assertEquals("wm", record?.backend)
    }

    @Test
    fun userResumeKeepsAnActiveWorkManagerBatch() = runTest {
        val harness = SchedulerHarness(sdk = 34, legal = false)
        val result = harness.wired.enqueue(request("a"), "existing")
        harness.scheduler.noteUserInitiated()
        harness.scheduler.schedule(result.created.single().taskId)
        assertEquals(1, harness.work.enqueued.size)
        assertTrue(harness.uidt.registered.isEmpty())
        assertEquals("wm", harness.scheduler.plans.last().backend)
    }

    @Test
    fun api33_enqueue_usesLongRunningWmWithNetwork_finalizeHasNone() = runTest {
        val harness = SchedulerHarness(sdk = 33)
        val batchId = harness.wired.enqueue(request("a"), "s1").batchId
        val transfer = harness.work.enqueued.single { it.kind == DownloadWorkKind.TRANSFER }
        assertEquals(DownloadWorkNames.transfer(batchId), transfer.uniqueName)
        assertTrue(transfer.requiresNetwork)
        assertEquals(0, harness.uidt.registered.size)
        harness.scheduler.enqueueFinalize(batchId)
        val finalize = harness.work.enqueued.single { it.kind == DownloadWorkKind.FINALIZE }
        assertFalse(finalize.requiresNetwork)
    }

    @Test
    fun api34_confirm_registersOneUidtJobPerBatch() = runTest {
        val harness = SchedulerHarness(sdk = 34)
        val result = harness.wired.enqueueBatch(
            snapshot = BatchSnapshot(
                source = BatchSource.VIDEO,
                name = "B",
                items = listOf(request("a"), request("b")),
            ),
            selection = BatchSelection(indexes = setOf(0, 1)),
            submissionId = "s1",
        )
        assertEquals(1, harness.uidt.registered.size)
        assertEquals(result.batchId, harness.uidt.registered.single().batchId)
        assertEquals(0, harness.work.enqueued.count { it.kind == DownloadWorkKind.TRANSFER })
        assertEquals(
            DownloadWorkNames.notificationId(result.batchId),
            harness.notifications.posted.first().first,
        )
    }

    @Test
    fun api34_resume_registersUidt_networkDoesNot() = runTest {
        val harness = SchedulerHarness(sdk = 34)
        val id = harness.wired.enqueue(request("a"), "s1").created.single().taskId
        harness.uidt.registered.clear()
        harness.wired.pause(DownloadTarget.Task(id))
        harness.wired.resume(DownloadTarget.Task(id))
        assertEquals(1, harness.uidt.registered.size)
        harness.uidt.registered.clear()
        val gen = harness.repo.transact { getTask(id) }!!.executionGeneration
        harness.wired.reportExecution(id, gen, DownloadStatus.WAITING_NETWORK)
        harness.wired.onNetworkRestored()
        assertTrue(harness.uidt.registered.isEmpty())
    }

    @Test
    fun duplicateSchedule_orSystemRestore_doesNotDoubleRun() = runTest {
        val harness = SchedulerHarness(sdk = 33)
        val batchId = harness.wired.enqueue(request("a"), "s1").batchId
        assertEquals(1, harness.work.enqueued.size)
        val taskId = harness.wired.ownedTaskIds(batchId).single()
        harness.scheduler.repair(taskId)
        assertEquals(1, harness.work.enqueued.size)
        assertEquals("already-present", harness.scheduler.plans.last().outcome)

        val h34 = SchedulerHarness(sdk = 34)
        val batch34 = h34.wired.enqueue(request("a"), "s2").batchId
        val jobId = h34.uidt.registered.single().jobId
        h34.uidt.restoredIds += jobId
        h34.scheduler.noteRestored(batch34)
        assertEquals(1, h34.uidt.registered.size)
    }

    @Test
    fun foregroundTypes_api35MuxUsesMediaProcessing_saveUsesDataSync() {
        assertEquals(
            DownloadForegroundTypes.DATA_SYNC,
            DownloadForegroundTypes.forWork(33, DownloadWorkKind.TRANSFER),
        )
        assertEquals(
            DownloadForegroundTypes.DATA_SYNC,
            DownloadForegroundTypes.forWork(34, DownloadWorkKind.SAVE),
        )
        assertEquals(
            DownloadForegroundTypes.MEDIA_PROCESSING,
            DownloadForegroundTypes.forWork(35, DownloadWorkKind.MUX),
        )
        assertEquals(
            DownloadForegroundTypes.MEDIA_PROCESSING,
            DownloadForegroundTypes.forWork(35, DownloadWorkKind.FINALIZE),
        )
        assertEquals(DownloadForegroundTypes.NONE, DownloadForegroundTypes.forWork(28, DownloadWorkKind.TRANSFER))
    }
}
