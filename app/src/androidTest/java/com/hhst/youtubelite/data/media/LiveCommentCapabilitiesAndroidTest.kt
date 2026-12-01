package com.hhst.youtubelite.data.media

import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.App
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.home.HomeActivity
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.io.File
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class LiveCommentCapabilitiesAndroidTest {
    @get:Rule val foreground = ActivityScenarioRule(HomeActivity::class.java)
    @Test fun compareTopFreshNewestAndSelectedNewestWithoutCreatingContent() = runBlocking(Dispatchers.IO) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("commentCapabilities") == "1")
        val context = instrumentation.targetContext
        val app = context.applicationContext as App
        runCatching { app.restoreSavedSession().await() }
        if (!MediaSession.signedIn()) app.restoreSavedSession(retry = true).await()
        check(MediaSession.signedIn())
        val account = MediaSession.snapshot().accountId
        val out = File(context.filesDir, "live-comment-capabilities/result").apply { mkdirs() }
        val rows = mutableListOf<Map<String, Any?>>()
        val pages = mutableListOf<Map<String, Any?>>()
        val client = MediaClient(GlobalContext.get().get<OkHttpClient>()) {
            MediaSession.freshContext().also { check(it.signedIn && it.accountId == account) }
        }
        fun save(complete: Boolean = false) {
            File(out, "result.json").writeText(TestJson.any(mapOf("complete" to complete,
                "hasChannelHandle" to !MediaSession.selectedAccount()?.handle.isNullOrBlank(),
                "responses" to rows, "pages" to pages, "businessMutations" to 0,
                "accountDataCleared" to false, "televisionContacted" to false)))
        }
        fun transport(label: String, delegate: HttpClient) = object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply {
                check(URI(request.url).path in setOf("/youtubei/v1/next", "/youtubei/v1/browse")) {
                    "Read-only probe rejected an unexpected endpoint"
                }
                val reply = delegate.execute(request)
                File(out, "private-$label-${rows.size}.json").writeText(reply.body)
                val capabilities = mutableListOf<Map<String, String>>()
                fun walk(value: Any?, path: String) {
                    when (value) {
                        is JSONObject -> value.keys().forEach { key ->
                            if (key in setOf("channelCreationServiceEndpoint", "createCommentEndpoint",
                                    "commentSimpleboxRenderer", "commentsSimpleboxRenderer"))
                                capabilities += mapOf("key" to key, "path" to "$path/$key")
                            walk(value.opt(key), "$path/$key")
                        }
                        is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i), "$path/$i")
                    }
                }
                runCatching { JSONObject(reply.body) }.getOrNull()?.let { walk(it, "") }
                rows += mapOf("label" to label, "status" to reply.status, "bodyBytes" to reply.body.toByteArray().size,
                    "capabilities" to capabilities)
                save(); return reply
            }
        }
        val video = "aqz-KE-bpKQ"
        val session = MediaSession.coreSession()
        val topThread = client.read { _, http ->
            DiscussionSession(session).openVideo(video, http = transport("top-open", http)).requireValue()
        }
        val top = client.read { _, http -> topThread.load(0, transport("top-load", http)).requireValue() }
        pages += mapOf("path" to "top", "canCreate" to top.canCreate, "turnedOff" to top.turnedOff,
            "sortCount" to top.sortOrders.size, "comments" to top.comments.size)
        save()
        val newestThread = client.read { _, http ->
            DiscussionSession(session).openVideo(video, http = transport("newest-open", http)).requireValue()
        }
        val newest = client.read { _, http -> newestThread.load(1, transport("newest-load", http)).requireValue() }
        pages += mapOf("path" to "fresh-newest", "canCreate" to newest.canCreate, "turnedOff" to newest.turnedOff,
            "sortCount" to newest.sortOrders.size, "comments" to newest.comments.size)
        top.sortOrders.getOrNull(1)?.let { order ->
            val switched = client.read { _, http -> topThread.sort(order, transport("top-to-newest", http)).requireValue() }
            pages += mapOf("path" to "top-to-newest", "canCreate" to switched.canCreate,
                "turnedOff" to switched.turnedOff, "comments" to switched.comments.size)
        }
        save(true)
    }
}
