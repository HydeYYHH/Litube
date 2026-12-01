package com.hhst.youtubelite.data.media
import java.util.concurrent.atomic.AtomicInteger

import android.os.SystemClock
import android.util.AtomicFile
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.App
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.home.HomeActivity
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import com.hhst.youtubelite.diagnostics.AppLog

/** Canonical readbacks, never lagging menu checkmarks. One owned private playlist and an initially absent Watch Later item; never removes an existing user item. */
class CanonicalLiveMembershipAndroidTest {
    @get:Rule val foreground = ActivityScenarioRule(HomeActivity::class.java)
    @Test fun savesHaveStableReadbackAndAllTemporaryStateIsRestored(): Unit = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("canonicalLiveMembership") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as App
        runCatching { app.restoreSavedSession().await() }
        if (!MediaSession.signedIn()) app.restoreSavedSession(retry = true).await()
        check(MediaSession.signedIn())
        val account = MediaSession.snapshot().accountId
        val run = requireNotNull(args.getString("evidenceRun")).also { require(it.matches(Regex("[A-Za-z0-9_-]+"))) }
        val out = File(context.filesDir, "live-canonical-membership/$run").apply { mkdirs() }
        val journal = AtomicFile(File(out, "recovery.json")); check(!journal.baseFile.exists())
        val video = "aqz-KE-bpKQ"; val title = "LiTube test $run"
        val createdId = AtomicReference<String?>(); var originalWl: Boolean? = null; var wlAttempted = false
        var wlCleaned = false; var playlistCleaned = false
        val ownedPhase = AtomicReference<String?>()
        val responseSequence = AtomicInteger()
        val rows = mutableListOf<Map<String, Any?>>()
        val reads = mutableListOf<Map<String, Any?>>()
        val failures = mutableListOf<String>()
        fun guard() { check(MediaSession.signedIn() && MediaSession.snapshot().accountId == account) }
        fun checkpoint() {
            val stream = journal.startWrite()
            try {
                stream.write(TestJson.any(mapOf("video" to video, "title" to title, "playlistId" to createdId.get(),
                    "originalWatchLater" to originalWl, "watchLaterAttempted" to wlAttempted,
                    "watchLaterCleaned" to wlCleaned, "playlistCleaned" to playlistCleaned)).toByteArray())
                stream.fd.sync(); journal.finishWrite(stream)
            } catch (error: Throwable) { journal.failWrite(stream); throw error }
        }
        fun report(complete: Boolean = false) = File(out, "result.json").writeText(TestJson.any(mapOf(
            "complete" to complete, "cleanupPassed" to (wlCleaned && playlistCleaned), "stages" to rows,
            "reads" to reads, "failures" to failures, "accountDataCleared" to false, "televisionContacted" to false)))
        suspend fun <T> phase(name: String, operation: suspend () -> T): T? {
            val start = SystemClock.elapsedRealtime(); val row = linkedMapOf<String, Any?>("name" to name)
            try { guard(); ownedPhase.set(name); return operation().also { row["ok"] = true } }
            catch (error: Throwable) {
                row["ok"] = false; row["errorType"] = error.javaClass.simpleName
                if (error is MediaException) { row["failureKind"] = error.failure.kind.name; row["failureCode"] = error.failure.code }
                failures += name; if (error is CancellationException) throw error; return null
            } finally { ownedPhase.compareAndSet(name,null); row["elapsedMs"] = SystemClock.elapsedRealtime() - start; rows += row; report() }
        }
        val di = GlobalContext.get().get<MediaClient>()
        val raw = di.javaClass.getDeclaredField("http").apply { isAccessible = true }.get(di) as OkHttpClient
        val capture = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            if (chain.request().url.encodedPath.endsWith("/playlist/create") && response.isSuccessful) {
                runCatching { JSONObject(response.peekBody(1024L * 1024).string()).optString("playlistId") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }?.let { createdId.set(it); checkpoint() }
            }
            val phase=ownedPhase.get()
            if (createdId.get()!=null && phase in setOf("playlist.initialContents","playlist.removedRead","playlist.add","playlist.addedRead") && chain.request().url.encodedPath.endsWith("/browse") && response.isSuccessful) {
                // This traced client is exclusive to the test; these phases read only its generated playlist.
                val folder=File(out,"private-owned-responses").apply { mkdirs() }
                File(folder,"${responseSequence.incrementAndGet()}-$phase.json").writeText(response.peekBody(8L*1024*1024).string())
            }
            response
        }
        val traced = raw.newBuilder().apply { interceptors().add(0, capture) }.build()
        val provider: () -> RequestContext = { guard(); MediaSession.freshContext() }
        val scriptField = di.javaClass.declaredFields.firstOrNull { it.name == "interpreterHttp" }
        val client = if (scriptField == null) MediaClient(traced, provider) else {
            val script = scriptField.apply { isAccessible = true }.get(di) as OkHttpClient
            MediaClient::class.java.getConstructor(OkHttpClient::class.java, OkHttpClient::class.java, Function0::class.java)
                .newInstance(traced, script, provider)
        }
        val saves = MediaSaveRepository(client)
        suspend fun membership(id: String): Boolean? = client.read { current, http ->
            when (loadPlaylistMembership(id.removePrefix("VL"), video, current, http).requireValue()) {
                PlaylistPresence.PRESENT -> true
                PlaylistPresence.ABSENT -> false
                else -> null
            }
        }

        suspend fun stable(label: String, id: String, expected: Boolean? = null): Boolean {
            var previous: Boolean? = null; var consecutive = 0
            for (pause in listOf(0L, 100L, 250L, 500L)) {
                if (pause > 0) delay(pause)
                val state = membership(id); reads += mapOf("label" to label, "state" to state, "elapsedMs" to SystemClock.elapsedRealtime())
                consecutive = if (state != null && state == previous) consecutive + 1 else if (state != null) 1 else 0
                previous = state
                if (consecutive >= 2 && (expected == null || state == expected)) return requireNotNull(state)
            }
            error("Fresh target membership did not reach two matching known reads")
        }
        suspend fun entries(id: String): List<PlaylistVideo> {
            val entries = mutableListOf<PlaylistVideo>(); var cursor: String? = null; val visited = mutableSetOf<String>()
            repeat(8) {
                val page = client.read { current, http -> loadPlaylist(id, current, cursor, http).requireValue() }
                entries += page.videos
                val next = page.nextKey ?: return entries
                check(visited.add(next)); cursor = next
            }
            error("Playlist read did not reach its terminal page")
        }
        suspend fun createdAbsent(): Boolean {
            val id = createdId.get() ?: return true
            var cursor: String? = null; var recognized = false; val visited = mutableSetOf<String>()
            repeat(8) {
                val page = client.read { current, http -> loadLibrary(LibrarySection.PLAYLISTS, current, cursor, http).requireValue() }
                recognized = recognized || page.items.isNotEmpty() || page.groups.isNotEmpty() || page.tabs.isNotEmpty()
                if ((page.items + page.groups.flatMap { it.items }).any { it.kind == "playlist" && it.id.removePrefix("VL") == id.removePrefix("VL") }) return false
                val next = page.nextKey ?: return recognized
                check(visited.add(next)); cursor = next
            }
            return false
        }
        checkpoint()
        try {
            originalWl = stable("wl.initial", "WL"); checkpoint()
            if (originalWl == false) {
                phase("watchLater.add") { wlAttempted = true; checkpoint(); saves.saveWatchLater(video) }
                phase("watchLater.stableRead") { check(stable("wl.after-add", "WL", true)); check(entries("WL").any { it.videoId == video }) }
            } else rows += mapOf("name" to "watchLater.preservedExistingItem", "ok" to true, "mutation" to false)
            phase("playlist.createPrivate") { saves.create(title, "Temporary private integration test", video).also { createdId.set(it.id); checkpoint() } }
            createdId.get()?.let { id ->
                phase("playlist.initialContents") { check(entries(id).any { it.videoId == video }); check(stable("playlist.created", id, true)) }
                phase("playlist.remove") { saves.setContaining(id, video, false) }
                phase("playlist.removedRead") { check(!stable("playlist.removed", id, false)); check(entries(id).none { it.videoId == video }) }
                phase("playlist.add") { saves.setContaining(id, video, true) }
                phase("playlist.addedRead") { check(stable("playlist.added", id, true)); check(entries(id).any { it.videoId == video }) }
            }
        } finally {
            withContext(NonCancellable) {
                phase("watchLater.cleanup") {
                    if (wlAttempted) {
                        val issued = entries("WL").filter { it.videoId == video }.map { requireNotNull(it.setVideoId) }
                        if (issued.isNotEmpty()) client.write { current, http ->
                            editPlaylist("WL", issued.map { PlaylistChange.Remove(it) }, current, http).requireValue()
                        }
                    }
                    wlCleaned = originalWl != null && stable("wl.restored", "WL", originalWl) == originalWl
                        && (originalWl == true || entries("WL").none { it.videoId == video })
                    checkpoint(); check(wlCleaned)
                }
                val id = createdId.get()
                if (id == null) playlistCleaned = true else {
                    phase("playlist.delete") { client.write { current, http -> deletePlaylist(id, current, http).requireValue() } }
                    phase("playlist.cleanupRead") {
                        playlistCleaned = createdAbsent() && createdAbsent(); checkpoint(); check(playlistCleaned)
                    }
                }
                checkpoint(); report(true)
                File(out,"diagnostic.zip").writeBytes(AppLog.export(context).readBytes())
            }
        }
        check(wlCleaned && playlistCleaned && failures.isEmpty()) { "Review original mutation outcomes and durable cleanup record" }
    }
}
