package com.hhst.youtubelite.data.media

import android.content.Intent
import android.os.Process
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.App
import com.hhst.youtubelite.comments.domain.*
import com.hhst.youtubelite.comments.presentation.CommentsReadStage
import com.hhst.youtubelite.comments.presentation.CommentsViewModel
import com.hhst.youtubelite.comments.presentation.commentsReadFailureFields
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.settings.SettingsActivity
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Production DI and ViewModel read path only. No comment mutations or response/token exports. */
class LiveCommentReadAndroidTest {
    @Test fun diagnoseInitialSortingPagingAndAvailableRepliesWithoutWrites() = runBlocking(Dispatchers.IO) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("commentReadProbe") == "1")
        check(Process.myUid() / 100_000 == 0 && !ContentSource.fixtures)
        val video = (args.getString("videoId") ?: "fDjbYXl-jXo").also { require(it.matches(Regex("[A-Za-z0-9_-]{11}"))) }
        val run = (args.getString("evidenceRun") ?: "read-${SystemClock.elapsedRealtime()}")
            .also { require(it.matches(Regex("[A-Za-z0-9_-]{1,80}"))) }
        val context = instrumentation.targetContext
        val out = File(context.filesDir, "live-comment-read/$run").apply { mkdirs() }
        check(!File(out, "result.json").exists()) { "Use a new evidenceRun" }
        val rows = mutableListOf<Map<String, Any?>>()
        val operations = AtomicInteger()
        val blockedWrites = AtomicInteger()
        val store = ViewModelStore()
        var model: CommentsViewModel? = null
        var complete = false
        var passed = false
        var newestVerified = false
        var generation: Long? = null
        var activePhase = "session.restore"
        fun state(): Map<String, Any?> {
            val current = model?.uiState?.value ?: return mapOf("content" to "UNCREATED")
            val ready = current.content as? CommentsContent.Ready
            return mapOf("content" to current.content.javaClass.simpleName, "sort" to current.sort.name,
                "threads" to ready?.threads?.size, "loadingMore" to ready?.loadingMore,
                "loadMoreFailed" to ready?.loadMoreFailed, "refreshing" to current.refreshing,
                "replyLoads" to ready?.threads?.count { it.repliesLoading },
                "replyFailures" to ready?.threads?.count { it.repliesFailed })
        }
        fun save() {
            File(out, "result.json").writeText(TestJson.any(mapOf("complete" to complete, "passed" to passed,
                "videoId" to video, "newestVerified" to newestVerified, "businessReadOperations" to operations.get(),
                "rows" to synchronized(rows) { rows.toList() }, "productionDi" to true, "realViewModel" to true,
                "businessWrites" to 0, "accountDataCleared" to false, "televisionContacted" to false,
                "blockedWriteAttempts" to blockedWrites.get(),
                "phaseTimeoutMs" to 20_000, "maxBusinessReadOperations" to 8, "groupTimeoutMs" to 120_000,
                "bodiesHeadersAndTokensExported" to false)))
        }
        fun record(row: Map<String, Any?>) { synchronized(rows) { rows += row } }
        suspend fun <T> observe(label: String, phase: CommentsReadStage, sort: CommentSort,
            read: suspend (MutableMap<String, Any?>) -> T): T {
            check(operations.incrementAndGet() <= 8) { "Read operation budget exhausted" }
            val started = SystemClock.elapsedRealtime()
            val row = linkedMapOf<String, Any?>("phase" to label, "sort" to sort.name, "before" to state(),
                "failure_kind" to null, "failure_code" to null, "http_status" to null)
            try {
                check(MediaSession.signedIn() && MediaSession.snapshot().generation == generation) { "Session changed" }
                return read(row).also { row["ok"] = true }
            } catch (error: Exception) {
                row["ok"] = false
                row.putAll(commentsReadFailureFields(phase, sort, error))
                throw error
            } finally {
                row["elapsedMs"] = SystemClock.elapsedRealtime() - started
                record(row)
            }
        }
        suspend fun act(label: String, action: () -> Unit, needsRead: Boolean = true,
            settled: (CommentsUiState) -> Boolean): CommentsUiState {
            val before = operations.get()
            val started = SystemClock.elapsedRealtime()
            activePhase = label
            save()
            instrumentation.runOnMainSync(action)
            val result = withTimeout(20_000) {
                checkNotNull(model).uiState.first { (!needsRead || operations.get() > before) && settled(it) }
            }
            record(mapOf("phase" to "$label.state", "elapsedMs" to SystemClock.elapsedRealtime() - started,
                "state" to state()))
            save()
            return result
        }
        fun terminal(current: CommentsUiState) = current.content !is CommentsContent.Loading && !current.refreshing &&
            (current.content as? CommentsContent.Ready)?.loadingMore != true
        suspend fun optionalReads(label: String) {
            val vm = checkNotNull(model)
            var ready = vm.uiState.value.content as? CommentsContent.Ready
            if (ready?.nextCursor != null) {
                act("$label.next", { vm.onAction(CommentAction.LoadMore) }, settled = ::terminal)
                ready = vm.uiState.value.content as? CommentsContent.Ready
                check(ready?.loadMoreFailed != true) { "Continuation read failed" }
            } else record(mapOf("phase" to "$label.next", "attempted" to false, "reason" to "no_continuation"))
            val thread = ready?.threads?.firstOrNull { it.canLoadReplies }
            if (thread == null) {
                record(mapOf("phase" to "$label.replies", "attempted" to false, "reason" to "no_reply_capability"))
                return
            }
            val inline = thread.replies.isNotEmpty()
            act("$label.replies", { vm.onAction(CommentAction.ToggleReplies(thread.id)) }, needsRead = !inline) { current ->
                val row = (current.content as? CommentsContent.Ready)?.threads?.firstOrNull { it.id == thread.id }
                thread.id in current.expanded && row?.repliesLoading == false
            }
            var row = (vm.uiState.value.content as? CommentsContent.Ready)?.threads?.firstOrNull { it.id == thread.id }
            check(row?.repliesFailed != true) { "Replies read failed" }
            if (row?.repliesNextCursor != null) {
                act("$label.replies.next", { vm.onAction(CommentAction.LoadMoreReplies(thread.id)) }) { current ->
                    (current.content as? CommentsContent.Ready)?.threads?.firstOrNull { it.id == thread.id }?.repliesLoading == false
                }
                row = (vm.uiState.value.content as? CommentsContent.Ready)?.threads?.firstOrNull { it.id == thread.id }
                check(row?.repliesFailed != true) { "Replies continuation failed" }
            } else record(mapOf("phase" to "$label.replies.next", "attempted" to false, "reason" to "no_reply_continuation"))
            // Avoid automatic reload of an expanded Top thread when selecting Newest.
            instrumentation.runOnMainSync { vm.onAction(CommentAction.ToggleReplies(thread.id)) }
        }
        val host = ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java))
        try {
            withTimeout(120_000) {
                val app = context.applicationContext as App
                val restoreAt = SystemClock.elapsedRealtime()
                val initialRestore = runCatching { app.restoreSavedSession().await() }
                val retry = !MediaSession.signedIn()
                if (retry) app.restoreSavedSession(retry = true).await()
                record(mapOf("phase" to "session.setup", "elapsedMs" to SystemClock.elapsedRealtime() - restoreAt,
                    "initialFailureClass" to initialRestore.exceptionOrNull()?.javaClass?.simpleName,
                    "retriedAfterForeground" to retry))
                if (!MediaSession.signedIn()) {
                    val failure = (MediaSession.restoration.value as? AccountRestoration.Failed)?.failure
                    if (failure != null) throw MediaException(failure)
                    error("No signed-in session is available")
                }
                generation = MediaSession.snapshot().generation
                record(mapOf("phase" to "session.restore", "ok" to true, "signedIn" to true))
                val source = GlobalContext.get().get<ContentRepositories>().comments()
                val observed = object : CommentsRepository by source, CommentActions {
                    override val supportedMenuActions = source.supportedMenuActions
                    override suspend fun perform(request: CommentNavigationRequest): CommentMutation {
                        blockedWrites.incrementAndGet()
                        error("The read-only probe rejects all comment mutations")
                    }
                    override suspend fun comments(target: CommentTarget, sort: CommentSort, cursor: String?) =
                        observe("${sort.name.lowercase()}.${if (cursor == null) "initial" else "next"}",
                            if (cursor == null) CommentsReadStage.INITIAL else CommentsReadStage.CONTINUATION, sort) { row ->
                            source.comments(target, sort, cursor).also { page ->
                                row["threads"] = page.threads.size; row["nextPresent"] = page.nextCursor != null
                                row["turnedOff"] = page.turnedOff; row["sortFallback"] = page.sortFallback
                            }
                        }
                    override suspend fun repliesPage(target: CommentTarget, thread: CommentThread, cursor: String?) =
                        observe("replies.${if (cursor == null) "initial" else "next"}",
                            if (cursor == null) CommentsReadStage.INITIAL_REPLIES else CommentsReadStage.CONTINUATION_REPLIES,
                            checkNotNull(model).uiState.value.sort) { row ->
                            source.repliesPage(target, thread, cursor).also { page ->
                                row["replies"] = page.replies.size; row["nextPresent"] = page.nextCursor != null
                            }
                        }
                }
                instrumentation.runOnMainSync {
                    model = CommentsViewModel(observed, SavedStateHandle(), video, loadOnStart = false)
                    store.put("live-comment-read", checkNotNull(model))
                }
                val vm = checkNotNull(model)
                val top = act("top.initial", { vm.startLoading() }, settled = ::terminal)
                check(top.content is CommentsContent.Ready || top.content is CommentsContent.Empty) { "Initial Top comments unavailable" }
                optionalReads("top")
                val newest = act("newest.initial", { vm.onAction(CommentAction.SelectSort(CommentSort.Newest)) }, settled = ::terminal)
                val newestPage = synchronized(rows) { rows.lastOrNull { it["phase"] == "newest.initial" } }
                newestVerified = newest.sort == CommentSort.Newest && newestPage?.get("ok") == true &&
                    newestPage?.get("sortFallback") == false && (newest.content is CommentsContent.Ready || newest.content is CommentsContent.Empty)
                check(newestVerified) { "Newest was not independently offered and loaded" }
                optionalReads("newest")
                passed = synchronized(rows) { rows.none { it["ok"] == false } } && blockedWrites.get() == 0
                complete = true
            }
        } catch (error: Exception) {
            record(mapOf("phase" to "$activePhase.failed", "ok" to false, "state" to state()) +
                commentsReadFailureFields(CommentsReadStage.INITIAL, model?.uiState?.value?.sort ?: CommentSort.Top, error))
        } finally {
            val ownedJob = model?.viewModelScope?.coroutineContext?.get(Job)
            instrumentation.runOnMainSync { store.clear() }
            val stopped = withContext(NonCancellable) {
                withTimeoutOrNull(2_000) { ownedJob?.join(); true } ?: false
            }
            record(mapOf("phase" to "cleanup", "viewModelStopped" to stopped))
            passed = passed && stopped
            save()
            host.close()
        }
        assertTrue("Read-only comment probe failed; inspect live-comment-read/$run/result.json", passed && complete && newestVerified)
    }
}
