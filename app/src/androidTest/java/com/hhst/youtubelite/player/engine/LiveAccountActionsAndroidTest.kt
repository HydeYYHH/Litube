package com.hhst.youtubelite.data.media

import android.os.SystemClock
import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.App
import org.junit.Rule
import com.hhst.youtubelite.comments.domain.*
import com.hhst.youtubelite.comments.domain.CommentSort as AppCommentSort
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.watch.domain.VideoRating
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Opt-in production repository writes; every attempted mutation has a durable recovery record. */
class LiveAccountActionsAndroidTest {
    @get:Rule val foreground = ActivityScenarioRule(HomeActivity::class.java)
    @Test fun productionWritesAgreeWithFreshReadsAndRestoreTheirOriginalState() = runBlocking(Dispatchers.IO) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("liveAccountActions") == "1")
        assertFalse(ContentSource.fixtures)
        val baseHttp = GlobalContext.get().get<OkHttpClient>()
        // Use the production foreground host and shared restoration actor, including its explicit retry.
        val app = instrumentation.targetContext.applicationContext as App
        runCatching { app.restoreSavedSession().await() }
        if (!MediaSession.signedIn()) app.restoreSavedSession(retry = true).await()
        assertTrue("Log in with the dedicated account first", MediaSession.signedIn())
        val run = requireNotNull(args.getString("evidenceRun")).also { require(it.matches(Regex("[A-Za-z0-9_-]+"))) }
        val video = args.getString("writeVideoId", "aqz-KE-bpKQ")!!
        val out = File(instrumentation.targetContext.filesDir, "live-account-actions/$run").apply { mkdirs() }
        val journal = AtomicFile(File(out, "recovery.json"))
        check(!journal.baseFile.exists()) { "Review existing recovery before another write" }
        fun identity(): String {
            val current = MediaSession.snapshot()
            check(current.signedIn && current.accountId != null)
            val text = listOf(current.accountId, current.onBehalfOfUser, current.webSession?.accountIndex)
                .joinToString("|")
            return MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val account = identity()
        fun sameAccount() { check(identity() == account) { "Account changed; original account recovery is required" } }
        val stages = mutableListOf<Map<String, Any?>>()
        val network = mutableListOf<Map<String, Any?>>()
        val failures = mutableListOf<String>()
        val restore = linkedMapOf<String, Any?>("accountIdentity" to account, "video" to video)
        val playlistId = AtomicReference<String?>()
        val commentId = AtomicReference<String?>()
        val commentText = "LiTube integration test ${UUID.randomUUID()} (removing shortly)."
        fun checkpoint(key: String, value: Any?) = synchronized(restore) {
            restore[key] = value
            val bytes = TestJson.any(restore).toByteArray()
            val stream = journal.startWrite()
            try { stream.write(bytes); stream.fd.sync(); journal.finishWrite(stream) }
            catch (error: Throwable) { journal.failWrite(stream); throw error }
        }
        fun attempted(key: String) = synchronized(restore) { restore[key] == true }
        fun report(complete: Boolean = false, cleaned: Boolean = false) {
            File(out, "result.json").writeText(TestJson.any(mapOf(
                "complete" to complete, "cleanupPassed" to cleaned,
                "stages" to synchronized(stages) { stages.toList() },
                "network" to synchronized(network) { network.toList() },
                "failures" to synchronized(failures) { failures.toList() },
                "functionalOnly" to true, "notAnAbPair" to true,
                "uiFluidityTested" to false, "whole139Accepted" to false,
                "accountDataCleared" to false, "televisionContacted" to false)))
        }
        suspend fun <T> phase(name: String, block: suspend () -> T): T {
            val at = SystemClock.elapsedRealtime()
            val row = linkedMapOf<String, Any?>("name" to name, "startedMs" to at)
            instrumentation.sendStatus(2, android.os.Bundle().apply { putString("liveAction", "$name:start") })
            try { sameAccount(); return block().also { row["ok"] = true } }
            catch (error: Throwable) {
                row["ok"] = false; row["errorType"] = error.javaClass.simpleName
                if (error is MediaException) { row["failureKind"] = error.failure.kind.name; row["failureCode"] = error.failure.code }
                throw error
            } finally {
                row["elapsedMs"] = SystemClock.elapsedRealtime() - at
                synchronized(stages) { stages += row }; report()
                instrumentation.sendStatus(2, android.os.Bundle().apply { putString("liveAction", "$name:end") })
            }
        }
        suspend fun <T> attempt(name: String, block: suspend () -> T): T? = try { phase(name, block) }
        catch (error: Throwable) {
            if (error is CancellationException) throw error
            synchronized(failures) { failures += name }; null
        }
        val builder = baseHttp.newBuilder()
            .eventListenerFactory { call -> object : EventListener() {
                val at = SystemClock.elapsedRealtime()
                var headersMs: Long? = null
                var status: Int? = null
                val bodyBytes = AtomicLong()
                override fun responseHeadersEnd(call: Call, response: okhttp3.Response) {
                    headersMs = SystemClock.elapsedRealtime() - at; status = response.code
                }
                override fun responseBodyEnd(call: Call, byteCount: Long) { bodyBytes.addAndGet(byteCount) }
                fun finish(error: String?) {
                    synchronized(network) { network += mapOf("method" to call.request().method,
                        "endpoint" to URI(call.request().url.toString()).path, "status" to status,
                        "headersMs" to headersMs, "elapsedMs" to SystemClock.elapsedRealtime() - at,
                        "networkBodyBytes" to bodyBytes.get(), "errorType" to error) }
                }
                override fun callEnd(call: Call) = finish(null)
                override fun callFailed(call: Call, ioe: IOException) = finish(ioe.javaClass.simpleName)
            } }
        // Observe only the newly created playlist ID, after the installed decoding interceptors.
        builder.interceptors().add(0, Interceptor { chain ->
            val response = chain.proceed(chain.request())
            if (chain.request().url.encodedPath.endsWith("/playlist/create") && response.isSuccessful) {
                runCatching { JSONObject(response.peekBody(1024L * 1024).string()).optString("playlistId") }
                    .getOrNull()?.takeIf { it.isNotBlank() }?.let { playlistId.set(it); checkpoint("playlistId", it) }
            }
            response
        })
        val client = MediaClient(builder.build()) { sameAccount(); MediaSession.freshContext() }
        val actions = MediaVideoActions(client)
        val saves = MediaSaveRepository(client)
        val comments = MediaVideoCommentsRepository(client, null, MediaSession::coreSession)
        fun commentsReader() = MediaVideoCommentsRepository(client, null, MediaSession::coreSession)
        fun rating(value: String?): VideoRating = when (value) {
            "LIKE" -> VideoRating.Like; "DISLIKE" -> VideoRating.Dislike; "INDIFFERENT" -> VideoRating.None
            else -> error("Server rating state is unknown")
        }
        suspend fun watch() = client.read { context, http -> loadWatch(video, context, http = http).requireValue() }
        suspend fun membership(id: String): Boolean? = client.read { context, http ->
            loadPlaylistChoices(video, context, http).requireValue()
                .firstOrNull { it.id.removePrefix("VL") == id.removePrefix("VL") }?.containsState
        }
        val before = phase("watch.initial") { watch() }
        val originalRating = rating(before.rating)
        val channel = requireNotNull(before.channelId).also { require(it.isNotBlank()) }
        val originalSubscription = phase("subscription.initial") { client.read { context, http ->
            requireNotNull(loadChannel(channel, context, http = http).requireValue().subscribed)
        } }
        checkpoint("originalRating", originalRating.name)
        checkpoint("channel", channel)
        checkpoint("originalSubscribed", originalSubscription)
        val wantedRating = if (originalRating == VideoRating.Like) VideoRating.None else VideoRating.Like
        var originalWatchLater: Boolean? = null
        var cleanupPassed = true
        try {
            coroutineScope {
                listOf(async { attempt("rating.set") {
                    checkpoint("ratingAttempted", true); actions.rate(video, wantedRating, originalRating)
                } }, async { attempt("subscription.set") {
                    checkpoint("subscriptionAttempted", true); actions.subscribe(channel, !originalSubscription)
                } }).awaitAll()
            }
            attempt("rating.freshRead") { assertEquals(wantedRating, rating(watch().rating)) }
            attempt("subscription.freshRead") { client.read { context, http ->
                assertEquals(!originalSubscription, loadChannel(channel, context, http = http).requireValue().subscribed)
            } }
            originalWatchLater = attempt("watchLater.initial") { requireNotNull(membership("WL")) }
            originalWatchLater?.let { original ->
                checkpoint("originalWatchLater", original)
                attempt("watchLater.set") {
                    checkpoint("watchLaterAttempted", true)
                    if (!original) saves.saveWatchLater(video) else saves.setContaining("WL", video, false)
                    assertEquals(!original, membership("WL"))
                }
            }
            attempt("playlist.createPrivate") {
                checkpoint("playlistCreateAttempted", true)
                val created = saves.create("LiTube test $run", "Temporary private integration test", video)
                playlistId.set(created.id); checkpoint("playlistId", created.id)
                assertEquals(true, membership(created.id))
            }
            playlistId.get()?.let { id ->
                attempt("playlist.removeVideo") { saves.setContaining(id, video, false); assertEquals(false, membership(id)) }
                attempt("playlist.addVideo") { saves.setContaining(id, video, true); assertEquals(true, membership(id)) }
            }
            attempt("comment.open") { assertFalse(comments.comments(video, AppCommentSort.Newest, null).turnedOff) }
            attempt("comment.create") {
                checkpoint("commentText", commentText); checkpoint("commentCreateAttempted", true)
                val created = requireNotNull(comments.perform(CommentNavigationRequest.SubmitComment(video, commentText)).comment)
                commentId.set(created.id); checkpoint("commentId", created.id)
                assertEquals(commentText, created.body)
            }
            commentId.get()?.let { id -> attempt("comment.freshRead") {
                val page = commentsReader().comments(video, AppCommentSort.Newest, null)
                assertTrue(page.threads.any { it.id == id && it.body == commentText })
            } }
        } finally {
            withContext(NonCancellable) {
                if (attempted("commentCreateAttempted")) {
                    val cleaned = attempt("comment.cleanup") {
                        var id = commentId.get()
                        var repository = comments
                        if (id == null) {
                            repository = commentsReader()
                            val page = repository.comments(video, AppCommentSort.Newest, null)
                            id = page.threads.singleOrNull { it.body == commentText && it.ownedByViewer }?.id
                            check(id != null) { "Comment creation outcome requires recovery; do not replay it" }
                            commentId.set(id); checkpoint("commentId", id)
                        }
                        val knownId = requireNotNull(id)
                        repository.perform(CommentNavigationRequest.DeleteComment(video, knownId, knownId))
                        val fresh = commentsReader().comments(video, AppCommentSort.Newest, null)
                        assertFalse(fresh.threads.any { it.id == id }); true
                    }
                    cleanupPassed = cleaned == true && cleanupPassed
                }
                playlistId.get()?.let { id ->
                    val cleaned = attempt("playlist.cleanup") {
                        client.write { context, http -> deletePlaylist(id, context, http).requireValue().action.requireConfirmation() }
                        val choices = saves.choices(video)
                        assertFalse(choices.any { it.id.removePrefix("VL") == id.removePrefix("VL") }); true
                    }
                    cleanupPassed = cleaned == true && cleanupPassed
                }
                if (attempted("playlistCreateAttempted") && playlistId.get() == null) cleanupPassed = false
                if (attempted("watchLaterAttempted")) {
                    val cleaned = attempt("watchLater.cleanup") {
                        saves.setContaining("WL", video, requireNotNull(originalWatchLater))
                        assertEquals(originalWatchLater, membership("WL")); true
                    }
                    cleanupPassed = cleaned == true && cleanupPassed
                }
                if (attempted("ratingAttempted")) {
                    val cleaned = attempt("rating.cleanup") {
                        actions.rate(video, originalRating, rating(watch().rating))
                        assertEquals(originalRating, rating(watch().rating)); true
                    }
                    cleanupPassed = cleaned == true && cleanupPassed
                }
                if (attempted("subscriptionAttempted")) {
                    val cleaned = attempt("subscription.cleanup") {
                        actions.subscribe(channel, originalSubscription)
                        client.read { context, http -> assertEquals(originalSubscription,
                            loadChannel(channel, context, http = http).requireValue().subscribed) }; true
                    }
                    cleanupPassed = cleaned == true && cleanupPassed
                }
                checkpoint("cleanupPassed", cleanupPassed)
                report(complete = true, cleaned = cleanupPassed)
            }
        }
        assertTrue("Every temporary mutation must be cleaned up", cleanupPassed)
        assertTrue("One or more real production operations failed: $failures", failures.isEmpty())
    }
}
