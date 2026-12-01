package com.hhst.youtubelite.data.media

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import com.hhst.youtubelite.extractor.AndroidActionAttestationProvider
import com.hhst.youtubelite.extractor.HeavyJsGate
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.util.concurrent.atomic.AtomicInteger

class WriteAttestationNetworkAndroidTest {
    @Test fun reversibleWritesCheckServerStateEvenWhenChallenged() = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("writeAttestation") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File(context.filesDir, "msc-channel-session-input.json")
        check(input.isFile) { "test_session_input_required" }
        val web = try {
            check(input.length() in 1L..262_144L)
            val data = JSONObject(input.readText())
            WebSession(data.getString("cookies"), data.optInt("accountIndex", 1))
        } finally { check(input.delete()) }
        val identity = AtomicReference(RequestContext(language = "en", region = "US", webSession = web))
        val snapshotCalls = AtomicInteger()
        val runtime = AndroidActionAttestationProvider(context,
            HeavyJsGate(), { identity.get().generation == it })
        identity.set(identity.get().copy(actionAttestationProvider = ActionAttestationProvider { challenge ->
            snapshotCalls.incrementAndGet()
            runtime.snapshot(challenge)
        }))
        val shapes = JSONArray()
        val stages = JSONArray()
        val failures = mutableListOf<String>()
        val tls = JSONArray()
        val base = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) {
                    val chain = generateSequence<Throwable>(ioe) { it.cause }.take(8).toList()
                    val messages = chain.map { it.message.orEmpty().lowercase() }
                    synchronized(tls) { tls.put(JSONObject()
                        .put("types", JSONArray(chain.map { it.javaClass.simpleName }))
                        .put("trustAnchor", messages.any { "trust anchor" in it })
                        .put("expired", chain.any { it is CertificateExpiredException })
                        .put("notYetValid", chain.any { it is CertificateNotYetValidException })
                        .put("hostname", messages.any { "hostname" in it })
                        .put("protocol", messages.any { "protocol" in it })) }
                }
            })
            .retryOnConnectionFailure(false).addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                val path = chain.request().url.encodedPath
                if (path.endsWith("/comment/create_comment")) {
                    val body = response.peekBody(4L * 1024 * 1024).string()
                    val owner = identity.get()
                    val scope = MessageDigest.getInstance("SHA-256").digest(
                        listOf(owner.accountId, owner.onBehalfOfUser, owner.webSession?.accountIndex).joinToString("|").toByteArray())
                        .joinToString("") { "%02x".format(it.toInt() and 255) }
                    File(context.filesDir, "msc-comment-mutation.json").writeText(
                        JSONObject().put("scope", scope).put("body", body).toString())
                    val shape = runCatching {
                        val root = JSONObject(body)
                        fun schema(value: Any?, depth: Int): Any = when {
                            value is JSONObject && depth > 0 -> JSONObject().apply {
                                value.keys().forEach { put(it, schema(value.opt(it), depth - 1)) }
                            }
                            value is JSONArray && depth > 0 -> JSONArray((0 until minOf(value.length(), 4)).map { schema(value.opt(it), depth - 1) })
                            value is JSONObject -> "object"
                            value is JSONArray -> "array"
                            value is String -> "string"
                            value is Number -> "number"
                            value is Boolean -> "boolean"
                            else -> "null"
                        }
                        JSONObject().put("endpoint", "comment_create").put("status", response.code).put("schema", schema(root, 8))
                    }.getOrElse { JSONObject().put("endpoint", "comment_create").put("parsed", false) }
                    synchronized(shapes) { shapes.put(shape) }
                }
                if (path.startsWith("/youtubei/v1/like/") || path.startsWith("/youtubei/v1/subscription/")) {
                    val shape = runCatching {
                        val root = JSONObject(response.peekBody(2L * 1024 * 1024).string())
                        val commands = JSONArray()
                        fun visit(value: Any?) {
                            when (value) {
                                is JSONObject -> {
                                    value.optJSONObject("runAttestationCommand")?.let { command ->
                                        commands.put(JSONObject().put("engagementType", command.optString("engagementType")
                                            .takeIf { it.matches(Regex("[A-Z_]{1,100}")) })
                                            .put("idKeys", JSONArray((0 until (command.optJSONArray("ids")?.length() ?: 0))
                                                .flatMap { command.getJSONArray("ids").optJSONObject(it)?.keys()?.asSequence()?.toList().orEmpty() }.distinct()))
                                            .put("keys", JSONArray(command.keys().asSequence().toList())))
                                    }
                                    value.keys().forEach { visit(value.opt(it)) }
                                }
                                is JSONArray -> for (i in 0 until value.length()) visit(value.opt(i))
                            }
                        }
                        visit(root)
                        JSONObject().put("endpoint", if (path.contains("/like/")) "rating" else "subscription")
                            .put("status", response.code).put("rootKeys", JSONArray(root.keys().asSequence().toList()))
                            .put("attestation", commands).put("frameworkUpdates", root.has("frameworkUpdates"))
                    }.getOrElse { JSONObject().put("parsed", false) }
                    synchronized(shapes) { shapes.put(shape) }
                }
                if (path.startsWith("/youtubei/v1/att/")) {
                    val shape = runCatching {
                        val root = JSONObject(response.peekBody(4L * 1024 * 1024).string())
                        val guard = root.optJSONObject("botguardData") ?: root.optJSONObject("bgChallenge")
                        JSONObject().put("endpoint", if (path.endsWith("/get")) "attestation_get" else "attestation_log")
                            .put("status", response.code).put("rootKeys", JSONArray(root.keys().asSequence().toList()))
                            .put("programKeys", JSONArray(guard?.keys()?.asSequence()?.toList().orEmpty()))
                    }.getOrElse { JSONObject().put("parsed", false) }
                    synchronized(shapes) { shapes.put(shape) }
                }
                response
            }.build()
        val client = MediaClient(base) { identity.get() }
        try {
            val account = AccountSession(identity.get())
            val installed = client.read { _, http -> account.install(web, http).requireValue() }
            identity.set(installed)
            stages.put(JSONObject().put("stage", "identity").put("ok", installed.signedIn))
            val video = args.getString("writeVideoId") ?: "eNX0i8mNCSM"
            fun voteFor(rating: String) = when (rating) { "LIKE" -> VideoVote.LIKE; "DISLIKE" -> VideoVote.DISLIKE; else -> VideoVote.UNLIKE }
            suspend fun watch() = client.read { current, http -> loadWatch(video, current, http = http).requireValue() }
            val before = watch()
            if (args.getString("capturedCommentReplay") == "1") {
                val stored = JSONObject(File(context.filesDir, "msc-comment-mutation.json").readText())
                val scope = MessageDigest.getInstance("SHA-256").digest(
                    listOf(installed.accountId, installed.onBehalfOfUser, installed.webSession?.accountIndex).joinToString("|").toByteArray())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                check(stored.getString("scope") == scope) { "captured_comment_account_mismatch" }
                val body = stored.getString("body")
                val entities = JSONObject(body).getJSONObject("frameworkUpdates").getJSONObject("entityBatchUpdate").getJSONArray("mutations")
                val expected = (0 until entities.length()).mapNotNull { entities.getJSONObject(it).optJSONObject("payload")
                    ?.optJSONObject("commentEntityPayload")?.optJSONObject("properties")?.optString("commentId")?.takeIf(String::isNotBlank) }.single()
                val replayAccount = AccountSession(installed.copy(actionAttestationProvider = ActionAttestationProvider { "captured-proof" }))
                val thread = client.read { _, http -> DiscussionSession(replayAccount).openVideo(video, http = http).requireValue() }
                client.read { _, http -> thread.load(http).requireValue() }
                var submitted = 0
                val local = object : HttpClient {
                    override fun execute(request: HttpRequest): HttpReply = when (URI(request.url).path) {
                        "/youtubei/v1/comment/create_comment" -> { submitted++; HttpReply(200, body) }
                        "/youtubei/v1/att/get" -> HttpReply(200, """{"challenge":"captured","botguardData":{"program":"fixture","interpreterScript":"globalThis.fixture={}"}}""")
                        "/youtubei/v1/att/log" -> HttpReply(200, """{"responseContext":{}}""")
                        else -> error("captured_comment_unexpected_endpoint")
                    }
                }
                val parsed = client.write { _, _ -> thread.create("Checking Litube integration; removing this comment shortly.", local) }
                val handle = parsed.value?.comment
                val valid = parsed.ok && parsed.value?.confirmed == true && handle?.content?.id == expected && submitted == 1
                stages.put(JSONObject().put("stage", "comment.capturedReplay").put("ok", valid)
                    .put("directHandle", handle != null).put("targetMatches", handle?.content?.id == expected)
                    .put("canDelete", handle?.permissions?.canDelete).put("canResolveActions", handle?.permissions?.canResolveActions))
                assertTrue("The captured server mutation must produce its own direct handle", valid)
                return@runBlocking
            }
            if (args.getString("recoverComment") == "1") {
                val thread = client.read { _, http -> DiscussionSession(account).openVideo(video, http = http).requireValue() }
                var page = client.read { _, http -> thread.load(1, http).requireValue() }
                var found: CommentHandle? = null
                var examined = 0
                for (index in 0 until 12) {
                    examined += page.comments.size
                    found = page.comments.firstOrNull {
                        it.content.text?.trim() == "Checking Litube integration; removing this comment shortly."
                    }
                    if (found != null || page.next == null) break
                    val next = page.next!!
                    page = client.read { _, http -> thread.next(next, http).requireValue() }
                }
                stages.put(JSONObject().put("stage", "comment.recovery").put("examined", examined).put("found", found != null))
                if (found != null) {
                    val journal = File(context.filesDir, "msc-comment-cleanup.json")
                    journal.writeText(JSONObject().put("video", video).put("comment", found.content.id)
                        .put("accountIndex", web.accountIndex).toString())
                    // The core resolves a delete capability for this exact handle and account; a visible matching text alone never authorizes a delete request.
                    val deleted = client.write { _, http -> thread.delete(found, http) }
                    val cleaned = deleted.ok && deleted.value?.confirmed == true
                    stages.put(JSONObject().put("stage", "comment.recoveryCleanup").put("ok", cleaned).put("code", deleted.error?.code))
                    if (cleaned) check(journal.delete())
                    assertTrue("Recovered comment cleanup is unconfirmed", cleaned)
                } else assertTrue("The submitted comment was not found in fresh comments", false)
                return@runBlocking
            }
            args.getString("cleanupSubscription")?.let { flag ->
                check(flag in setOf("0", "1"))
                val desired = flag == "1"
                val owner = requireNotNull(before.channelId)
                suspend fun readState() = client.read { current, http -> loadChannel(owner, current, http = http).requireValue().subscribed }
                var current = readState()
                check(current != null) { "subscription_state_required" }
                val receipt = if (current != desired) client.write { state, http -> subscribeChannel(owner, desired, state, http = http) } else null
                for (pause in listOf(0L, 250L, 750L, 1500L)) {
                if (pause > 0) delay(pause)
                    current = readState()
                    if (current == desired) break
                }
                val restored = current == desired
                stages.put(JSONObject().put("stage", "subscription.cleanupOnly").put("ok", restored)
                    .put("submitted", receipt != null).put("confirmed", receipt?.value?.confirmed).put("code", receipt?.error?.code))
                assertTrue("Subscription cleanup did not reach its recorded initial state", restored)
                return@runBlocking
            }
            if (args.getString("commentOnly") != "1") {
            check(before.rating in setOf("LIKE", "DISLIKE", "INDIFFERENT")) { "rating_state_required" }
            val wanted = if (before.rating == "LIKE") "INDIFFERENT" else "LIKE"
            val rating = client.write { current, http -> voteVideo(video, voteFor(wanted), current, http) }
            val after = watch()
            stages.put(JSONObject().put("stage", "rating").put("ok", rating.ok).put("confirmed", rating.value?.confirmed)
                .put("code", rating.error?.code).put("changed", after.rating == wanted))
            if (after.rating != before.rating) {
                client.write { current, http -> voteVideo(video, voteFor(before.rating!!), current, http) }
                val restored = watch().rating == before.rating
                stages.put(JSONObject().put("stage", "rating.cleanup").put("ok", restored))
                if (!restored) failures += "rating_cleanup"
            }
            if (!rating.ok || after.rating != wanted) failures += "rating"
            val channel = requireNotNull(before.channelId) { "channel_state_required" }
            suspend fun subscriptionState() = client.read { current, http -> loadChannel(channel, current, http = http).requireValue().subscribed }
            val initialSubscription = subscriptionState()
            check(initialSubscription != null) { "subscription_state_required" }
            stages.put(JSONObject().put("stage", "subscription.initialReadAgreement").put("agrees", initialSubscription == before.subscribed))
            val wantedSubscription = !initialSubscription
            val subscription = client.write { current, http -> subscribeChannel(channel, wantedSubscription, current, http = http) }
            val afterSubscription = watch()
            val observedSubscription = subscriptionState()
            stages.put(JSONObject().put("stage", "subscription").put("ok", subscription.ok)
                .put("confirmed", subscription.value?.confirmed).put("code", subscription.error?.code)
                .put("changed", observedSubscription == wantedSubscription)
                .put("watchReadAgrees", afterSubscription.subscribed == observedSubscription))
            if (observedSubscription != initialSubscription) {
                val cleanup = client.write { current, http -> subscribeChannel(channel, initialSubscription, current, http = http) }
                var restored = subscriptionState() == initialSubscription
                for (pause in listOf(250L, 750L, 1500L)) {
                    if (restored) break
                delay(pause)
                    restored = subscriptionState() == initialSubscription
                }
                stages.put(JSONObject().put("stage", "subscription.cleanup").put("ok", restored)
                    .put("confirmed", cleanup.value?.confirmed).put("code", cleanup.error?.code)
                    .put("metadata", JSONObject(cleanup.value?.metadata.orEmpty())))
                if (!restored) failures += "subscription_cleanup"
            }
            if (!subscription.ok || observedSubscription != wantedSubscription) failures += "subscription"
            }
            if (args.getString("commentWrite") == "1") {
                val thread = client.read { _, http -> DiscussionSession(account).openVideo(video, http = http).requireValue() }
                val comments = client.read { _, http -> thread.load(http).requireValue() }
                check(comments.canCreate) { "comment_creation_required" }
                val created = client.write { _, http -> thread.create("Checking Litube integration; removing this comment shortly.", http) }
                val directHandle = created.value?.comment
                var handle = directHandle
                if (handle == null) {
                    var fresh = client.read { _, http -> thread.load(1, http).requireValue() }
                    for (index in 0 until 12) {
                        handle = fresh.comments.firstOrNull { it.content.text?.trim() == "Checking Litube integration; removing this comment shortly." }
                        if (handle != null || fresh.next == null) break
                        val next = fresh.next!!
                        fresh = client.read { _, http -> thread.next(next, http).requireValue() }
                    }
                }
                stages.put(JSONObject().put("stage", "comment.create").put("ok", created.ok)
                    .put("confirmed", created.value?.confirmed).put("directHandle", directHandle != null)
                    .put("handle", handle != null).put("code", created.error?.code))
                if (handle != null) {
                    val journal = File(context.filesDir, "msc-comment-cleanup.json")
                    journal.writeText(JSONObject().put("video", video).put("comment", handle.content.id)
                        .put("accountIndex", web.accountIndex).toString())
                    val exact = handle
                    val deleted = client.write { _, http -> thread.delete(exact, http) }
                    val cleaned = deleted.ok && deleted.value?.confirmed == true
                    stages.put(JSONObject().put("stage", "comment.cleanup").put("ok", cleaned).put("code", deleted.error?.code))
                    if (cleaned) check(journal.delete()) else failures += "comment_cleanup"
                } else failures += "comment_handle"
                if (!created.ok || created.value?.confirmed != true || directHandle == null) failures += "comment_create"
            }
        } finally {
            DeviceEvidence.writeJson("write-attestation-network.json", JSONObject().put("stages", stages).put("shapes", shapes)
                .put("snapshots", snapshotCalls.get()).put("tls", tls).toString(2))
            base.connectionPool.evictAll()
        }
        assertTrue("Write checks failed: ${failures.joinToString()}", failures.isEmpty())
    }
}
