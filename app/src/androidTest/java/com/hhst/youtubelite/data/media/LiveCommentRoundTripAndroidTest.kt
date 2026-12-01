package com.hhst.youtubelite.data.media

import android.os.SystemClock
import android.util.AtomicFile
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.App
import com.hhst.youtubelite.comments.domain.CommentNavigationRequest
import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.domain.CommentThread
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.home.HomeActivity
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

/** One explicit create attempt, fresh reads, and recovery restricted to that exact comment. */
class LiveCommentRoundTripAndroidTest {
    @get:Rule val foreground = ActivityScenarioRule(HomeActivity::class.java)
    @Test fun oneCommentIsObservedAndRemovedWithoutReplayingCreation() = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("liveCommentRoundTrip") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as App
        runCatching { app.restoreSavedSession().await() }
        if (!MediaSession.signedIn()) app.restoreSavedSession(retry = true).await()
        check(MediaSession.signedIn())
        val account = MediaSession.snapshot().accountId
        val run = requireNotNull(args.getString("evidenceRun")).also { require(it.matches(Regex("[A-Za-z0-9_-]+"))) }
        val out = File(context.filesDir, "live-comment-roundtrip/$run").apply { mkdirs() }
        val journal = AtomicFile(File(out, "recovery.json"))
        check(!journal.baseFile.exists()) { "Review the existing comment recovery before another attempt" }
        val video = "aqz-KE-bpKQ"
        val text = "LiTube integration test ${UUID.randomUUID()} (removing shortly)."
        var id: String? = null
        var attempted = false
        var cleaned = false
        var createdReturned = false
        var observed = false
        val failures = mutableListOf<String>()
        val stages = mutableListOf<Map<String, Any?>>()
        val network = mutableListOf<Map<String, Any?>>()
        val createCalls = AtomicInteger()
        fun checkpoint() {
            val stream = journal.startWrite()
            try {
                stream.write(TestJson.any(mapOf("video" to video, "text" to text, "commentId" to id,
                    "attempted" to attempted, "cleaned" to cleaned)).toByteArray())
                stream.fd.sync(); journal.finishWrite(stream)
            } catch (error: Throwable) { journal.failWrite(stream); throw error }
        }
        fun report(complete: Boolean = false) {
            File(out, "result.json").writeText(TestJson.any(mapOf("complete" to complete,
                "cleanupPassed" to cleaned, "createReturned" to createdReturned, "freshReadObserved" to observed,
                "failures" to failures.toList(), "stages" to stages.toList(),
                "network" to synchronized(network) { network.toList() }, "commentCreateAttempts" to if (attempted) 1 else 0,
                "commentCreateCalls" to createCalls.get(),
                "accountDataCleared" to false, "televisionContacted" to false, "whole139Accepted" to false)))
        }
        suspend fun <T> phase(name: String, operation: suspend () -> T): T? {
            val start = SystemClock.elapsedRealtime(); val row = linkedMapOf<String, Any?>("name" to name)
            try {
                check(MediaSession.snapshot().accountId == account && MediaSession.signedIn())
                return operation().also { row["ok"] = true }
            } catch (error: Throwable) {
                row["ok"] = false; row["errorType"] = error.javaClass.simpleName
                if (error is MediaException) {
                    row["failureKind"] = error.failure.kind.name; row["failureCode"] = error.failure.code
                }
                failures += name
                if (error is CancellationException) throw error
                return null
            } finally { row["elapsedMs"] = SystemClock.elapsedRealtime() - start; stages += row; report() }
        }
        val http = GlobalContext.get().get<OkHttpClient>().newBuilder().eventListenerFactory {
            object : EventListener() {
                val start = SystemClock.elapsedRealtime(); var status: Int? = null
                override fun callStart(call: Call) {
                    if (call.request().url.encodedPath.endsWith("/comment/create_comment")) createCalls.incrementAndGet()
                }
                override fun responseHeadersEnd(call: Call, response: okhttp3.Response) { status = response.code }
                fun finish(call: Call, error: String?) { synchronized(network) {
                    network += mapOf("method" to call.request().method, "endpoint" to call.request().url.encodedPath,
                        "status" to status, "errorType" to error, "elapsedMs" to SystemClock.elapsedRealtime() - start)
                } }
                override fun callEnd(call: Call) = finish(call, null)
                override fun callFailed(call: Call, ioe: IOException) = finish(call, ioe.javaClass.simpleName)
            }
        }.build()
        val client = MediaClient(http) {
            MediaSession.freshContext().also { check(it.signedIn && it.accountId == account) }
        }
        fun repository() = MediaVideoCommentsRepository(client, null, MediaSession::coreSession)
        var owner = repository()
        suspend fun findOwn(): Pair<MediaVideoCommentsRepository, CommentThread>? {
            val reader = repository()
            var cursor: String? = null
            repeat(4) {
                val page = reader.comments(video, CommentSort.Newest, cursor)
                page.threads.singleOrNull { it.body == text && it.ownedByViewer && (id == null || it.id == id) }
                    ?.let { return reader to it }
                cursor = page.nextCursor ?: return null
            }
            return null
        }
        checkpoint()
        try {
            check(phase("comment.open") { owner.comments(video, CommentSort.Newest, null).also { check(!it.turnedOff) } } != null)
            phase("comment.create") {
                attempted = true; checkpoint()
                val created = requireNotNull(owner.perform(CommentNavigationRequest.SubmitComment(video, text)).comment)
                id = created.id; checkpoint(); createdReturned = true
                check(created.body == text)
            }
            phase("comment.freshRead") {
                for (delayMs in listOf(0L, 100L, 250L, 500L)) {
                    if (delayMs > 0) delay(delayMs)
                    findOwn()?.let { found -> id = found.second.id; owner = found.first; observed = true; checkpoint() }
                    if (observed) break
                }
                check(observed) { "The exact owned comment was not observed in fresh reads" }
            }
        } finally {
            withContext(NonCancellable) {
                if (attempted && createCalls.get() > 0) phase("comment.cleanup") {
                    if (id == null) findOwn()?.let { id = it.second.id; owner = it.first; checkpoint() }
                    val known = requireNotNull(id) { "Creation outcome unresolved; do not replay create" }
                    // Use the retained server-issued capability. A rejected delete is not silently retried.
                    var deleteError: Throwable? = null
                    try { owner.perform(CommentNavigationRequest.DeleteComment(video, known, known)) }
                    catch (error: Throwable) { deleteError = error }
                    var consecutiveAbsent = 0
                    for (delayMs in listOf(0L, 100L, 250L, 500L)) {
                        if (delayMs > 0) delay(delayMs)
                        if (findOwn() == null) consecutiveAbsent++ else consecutiveAbsent = 0
                        if (consecutiveAbsent >= 2) { cleaned = true; break }
                    }
                    checkpoint()
                    if (deleteError != null) throw deleteError
                    check(cleaned) { "The created comment is not confirmed removed" }
                }
                if (createCalls.get() == 0) { cleaned = true; checkpoint() }
                report(true)
            }
        }
        check(cleaned && createdReturned && observed && failures.isEmpty()) { "Review original phases and durable comment recovery" }
    }
}
