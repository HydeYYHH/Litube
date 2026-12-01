package com.hhst.youtubelite.data.media

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.post.domain.PostIdentity
import com.hhst.youtubelite.search.domain.*
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.CatalogSession
import com.liskovsoft.youtubeapi.videoinfo.V2.ChannelTabKind
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import com.liskovsoft.youtubeapi.videoinfo.V2.loadVisitorSession
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class MscSearchPostReadAndroidTest {
    private lateinit var network: MscLiveNetworkProbe
    private val activeStage = AtomicReference("idle")
    @Test fun issuedSearchFiltersAndPostEntryPointsRemainReadable() = runBlocking<Unit>(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("mscSearchPostRead") == "1")
        val stages = JSONArray()
        val shapes = JSONArray()
        val failures = mutableListOf<String>()
        val identity = AtomicReference(RequestContext(language = "en", region = "US", generation = 700_031))
        val base = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS).addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                val path = chain.request().url.encodedPath
                if (path == "/youtubei/v1/search" || path.startsWith("/post/")) {
                    val shape = runCatching {
                        val text = response.peekBody(16L * 1024 * 1024).string()
                        val root = if (path.startsWith("/post/")) {
                            val match = Regex("(?:var\\s+)?ytInitialData\\s*=\\s*").find(text)
                            match?.let { JSONTokener(text.substring(it.range.last + 1)).nextValue() as? JSONObject }
                        } else JSONObject(text)
                        if (root == null) JSONObject().put("parsed", false) else responseShape(root,
                            path.startsWith("/post/"), path.substringAfterLast('/'),
                            chain.request().body?.let { Buffer().also(it::writeTo).readUtf8() }?.let(::JSONObject)?.optString("query"))
                    }.getOrElse { JSONObject().put("parsed", false) }
                    shape.put("stage", activeStage.get())
                    synchronized(shapes) { shapes.put(shape) }
                }
                response
            }.build()
        val probe = MscLiveNetworkProbe(base,
            arguments.getString("liveProxyHost")?.takeIf(String::isNotBlank),
            arguments.getString("liveProxyPort")?.toIntOrNull() ?: 0,
            allowSignedIn = true) { identity.get() }
        network = probe
        try {
            withTimeout(600_000) {
                val anonymous = AccountSession(identity.get())
                val visitor = stage(stages, failures, "anonymous.bootstrap") {
                    probe.client.readIdempotent { context, http -> loadVisitorSession(context, http).requireValue() }
                }
                if (visitor != null) {
                    identity.set(anonymous.installVisitor(visitor))
                    inspect(probe, anonymous, stages, failures, "anonymous")
                }
                val input = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "msc-search-post-session-input.json")
                val web = if (arguments.getString("searchPostSessionInput") == "1" && input.isFile) try {
                    check(input.length() in 1L..262_144L) { "invalid_test_session_input" }
                    runCatching { JSONObject(input.readText()).let { WebSession(it.getString("cookies"), it.optInt("accountIndex", 0)) } }
                        .getOrElse { throw IllegalStateException("invalid_test_session_input") }
                } finally { check(input.delete()) { "test_session_input_cleanup_failed" } } else null
                stages.put(JSONObject().put("stage", "account.input").put("provided", web != null))
                if (web != null) {
                    // The read-only transport verifies these exact candidate headers during installation.
                    identity.set(identity.get().anonymous().copy(webSession = web))
                    val account = AccountSession(identity.get().anonymous())
                    val installed = stage(stages, failures, "account.validate") {
                        probe.client.read { _, http -> account.install(web, http).requireValue() }
                    }
                    if (installed != null) {
                        identity.set(installed)
                        inspect(probe, account, stages, failures, "account")
                    }
                }
            }
        } finally {
            DeviceEvidence.writeJson("msc-search-post-read.json", JSONObject().put("stages", stages)
                .put("shapes", shapes).put("network", probe.report()).toString(2))
            probe.http.connectionPool.evictAll()
            probe.http.dispatcher.executorService.shutdown()
        }
        assertTrue("Search/post read stages failed: ${failures.joinToString()}", failures.isEmpty())
    }

    private suspend fun inspect(probe: MscLiveNetworkProbe, session: AccountSession, stages: JSONArray,
        failures: MutableList<String>, label: String) {
        val search = MediaSearchRepository(probe.client, session = { session })
        repeat(3) { trial ->
            stage(stages, failures, "$label.search.layout.$trial") { search.search("blender open movie") }
        }
        val cases = listOf(SearchFilters()) + SearchResultType.entries.filter { it != SearchResultType.All }.map { SearchFilters(type = it) } +
            SearchUploadDate.entries.filter { it != SearchUploadDate.Anytime }.map { SearchFilters(uploaded = it) } +
            listOf(SearchFilters(type = SearchResultType.Shorts, uploaded = SearchUploadDate.ThisYear))
        for ((index, filter) in cases.withIndex()) {
            val page = stage(stages, failures, "$label.search.$index") { search.search("rose", filter) }
            if (page != null) {
                stages.put(JSONObject().put("stage", "$label.search.$index.result").put("type", filter.type.name)
                    .put("date", filter.uploaded.name).put("videos", page.results.size).put("shorts", page.shorts.size)
                    .put("channels", page.channels.size).put("playlists", page.playlists.size).put("next", page.nextCursor != null))
                page.nextCursor?.let { cursor -> stage(stages, failures, "$label.search.$index.next") {
                    search.next("rose", filter, cursor)
                } }
            }
        }
        var native = stage(stages, failures, "$label.native.initial") { search.search("rose") }
        val steps = listOf<Pair<SearchDimension, (SearchSelection) -> Boolean>>(
            SearchDimension.TYPE to { it.type == SearchItemKind.VIDEO },
            SearchDimension.UPLOAD_DATE to { it.uploaded == SearchUploadDate.ThisYear },
            SearchDimension.ORDER to { it.order == SearchOrder.POPULARITY },
            SearchDimension.DURATION to { it.duration == SearchDuration.UNDER_THREE_MINUTES },
            SearchDimension.FEATURES to { SearchFeature.HD in it.features },
        )
        for ((dimension, predicate) in steps) {
            val option = native?.filterGroups?.singleOrNull { it.dimension == dimension }?.options
                ?.singleOrNull { it.available && it.selection?.let(predicate) == true }
            stages.put(JSONObject().put("stage", "$label.native.option").put("dimension", dimension.name)
                .put("present", option != null))
            if (option == null) { failures += "$label.native.${dimension.name}"; break }
            native = stage(stages, failures, "$label.native.${dimension.name}") { search.selectFilter("rose", option.id!!) }
            val selection = native?.appliedFilters?.selection
            stages.put(JSONObject().put("stage", "$label.native.selection").put("dimension", dimension.name)
                .put("type", selection?.type?.name).put("date", selection?.uploaded?.name)
                .put("duration", selection?.duration?.name).put("order", selection?.order?.name)
                .put("features", selection?.features?.size ?: 0))
        }
        native?.let { selected ->
            val filters = requireNotNull(selected.appliedFilters)
            selected.nextCursor?.let { stage(stages, failures, "$label.native.next") { search.next("rose", filters, it) } }
            val refreshed = stage(stages, failures, "$label.native.refresh") { search.search("rose", filters) }
            stages.put(JSONObject().put("stage", "$label.native.refresh.result").put("preserved", refreshed?.appliedFilters == filters))
        }
        val catalog = CatalogSession(session)
        val repository = MediaPostRepository(probe.client) { session }
        for ((channelIndex, channel) in listOf("@YouTube", "@MrBeast", "@LinusTechTips").withIndex()) {
            val posts = stage(stages, failures, "$label.posts.$channelIndex.list") {
                probe.client.readIdempotent { _, http -> catalog.channel(channel, ChannelTabKind.POSTS, http).requireValue() }
            }
            stages.put(JSONObject().put("stage", "$label.posts.$channelIndex.list.result")
                .put("posts", posts?.items?.count { it.post != null } ?: 0).put("next", posts?.next != null))
            val samples = posts?.items.orEmpty().mapNotNull { it.post?.post }.distinctBy {
                when { it.video != null -> "video"; it.quiz != null -> "quiz"; it.poll != null -> "poll"
                    it.images.size > 1 -> "multi"; it.images.size == 1 -> "image"; else -> "text" }
            }.take(6)
            for ((index, item) in samples.withIndex()) {
                for ((entry, channelId) in listOf("permalink" to "", "channel" to item.authorId.orEmpty())) {
                    val post = stage(stages, failures, "$label.posts.$channelIndex.$index.$entry") {
                        repository.post(PostIdentity(channelId, item.postId))
                    }
                    if (post != null) stages.put(JSONObject().put("stage", "$label.posts.$channelIndex.$index.$entry.result")
                        .put("identityMatches", post.identity.postId == item.postId).put("authorPresent", post.author.channelId.isNotBlank())
                        .put("images", post.images.size).put("poll", post.poll != null)
                        .put("sourceVideo", item.video != null).put("sourceQuiz", item.quiz != null))
                }
            }
        }
    }

    private suspend fun <T> stage(stages: JSONArray, failures: MutableList<String>, label: String,
        operation: suspend () -> T): T? {
        val started = System.nanoTime()
        activeStage.set(label)
        return try { network.sample(label, operation).also { stages.put(JSONObject().put("stage", label).put("ok", true)
            .put("elapsedMs", (System.nanoTime() - started) / 1_000_000)) } }
        catch (error: Exception) {
            val failure = (error as? RequestException)?.failure
            failures += label
            stages.put(JSONObject().put("stage", label).put("ok", false).put("kind", failure?.kind?.name ?: "EXCEPTION")
                .put("code", failure?.code ?: "read_failed").put("causeClass", error.javaClass.simpleName)
                .put("elapsedMs", (System.nanoTime() - started) / 1_000_000))
            null
        }
    }

    private fun responseShape(root: JSONObject, postDocument: Boolean, requestedPost: String, query: String?): JSONObject {
        val renderers = JSONArray()
        val ownedSchema = JSONArray()
        val protocolName = Regex("[a-z][A-Za-z0-9]{0,79}")
        val carriers = setOf("contents", "items", "primaryContents", "secondaryContents", "content", "tabs", "header",
            "subMenu", "continuationContents", "continuationItems", "continuations", "onResponseReceivedActions",
            "onResponseReceivedEndpoints", "onResponseReceivedCommands", "appendContinuationItemsAction",
            "reloadContinuationItemsCommand", "navigationEndpoint", "continuationEndpoint", "commandMetadata",
            "webCommandMetadata", "continuationCommand", "nextContinuationData", "reloadContinuationData")
        fun type(value: Any?): String = when (value) {
            is JSONObject -> "object"; is JSONArray -> "array"; is String -> "string"
            is Boolean -> "boolean"; is Number -> "number"; else -> "null"
        }
        fun structure(value: Any?, path: String, depth: Int = 0) {
            if (ownedSchema.length() >= 1000 || depth > 24) return
            when (value) {
                is JSONObject -> {
                    val fields = JSONObject()
                    value.keys().asSequence().filter { protocolName.matches(it) }.forEach { fields.put(it, type(value.opt(it))) }
                    val record = JSONObject().put("path", path).put("fields", fields)
                    if (value.has("slot")) record.put("slotIsHeader", value.optString("slot") == "RELOAD_CONTINUATION_SLOT_HEADER")
                        .put("slotIsBody", value.optString("slot") == "RELOAD_CONTINUATION_SLOT_BODY")
                    if (value.has("targetId")) record.put("targetIsSearchFeed", value.optString("targetId") == "search-feed")
                    if (value.has("apiUrl")) record.put("routeIsSearch", value.optString("apiUrl") == "/youtubei/v1/search")
                    ownedSchema.put(record)
                    value.keys().forEach { name ->
                        if (name in carriers || name.endsWith("Renderer") || name.endsWith("ViewModel"))
                            structure(value.opt(name), "$path/$name", depth + 1)
                    }
                }
                is JSONArray -> {
                    ownedSchema.put(JSONObject().put("path", path).put("length", value.length()))
                    for (index in 0 until value.length()) structure(value.opt(index), "$path[]", depth + 1)
                }
            }
        }
        if (!postDocument) structure(root, "root")
        var nodes = 0
        fun visit(value: Any?, depth: Int = 0) {
            if (++nodes > 150_000 || depth > 96) return
            when (value) {
                is JSONObject -> value.keys().forEach { name ->
                    val item = value.opt(name)
                    if (name in setOf("searchFilterGroupRenderer", "searchFilterRenderer", "searchSubMenuRenderer", "searchHeaderRenderer",
                            "backstagePostThreadRenderer", "backstagePostRenderer", "postRenderer", "postActionButtonsRenderer",
                            "backstageImageRenderer", "postMultiImageRenderer", "videoRenderer", "quizRenderer", "pollRenderer",
                            "sectionListRenderer", "itemSectionRenderer") && item is JSONObject) {
                        val shape = JSONObject().put("renderer", name).put("fields", JSONArray(item.keys().asSequence().toList()))
                        if (name == "searchFilterRenderer") {
                            val endpoint = item.optJSONObject("navigationEndpoint")
                            val search = endpoint?.optJSONObject("searchEndpoint")
                            shape.put("endpointKinds", JSONArray(endpoint?.keys()?.asSequence()?.toList().orEmpty()))
                                .put("paramsPresent", !search?.optString("params").isNullOrEmpty())
                                .put("selected", item.optString("status") == "FILTER_STATUS_SELECTED")
                                .put("queryMatches", search?.has("query") != true || search?.optString("query") == query)
                        }
                        if (name in setOf("backstagePostRenderer", "postRenderer"))
                            shape.put("postIdMatches", !postDocument || item.optString("postId") == requestedPost)
                        renderers.put(shape)
                    }
                    visit(item, depth + 1)
                }
                is JSONArray -> for (index in 0 until value.length()) visit(value.opt(index), depth + 1)
            }
        }
        visit(root)
        return JSONObject().put("parsed", true).put("postDocument", postDocument)
            .put("rootFields", JSONArray(root.keys().asSequence().toList())).put("renderers", renderers)
            .put("ownedSchema", ownedSchema)
    }

}
