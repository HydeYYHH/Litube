package com.hhst.youtubelite.data.media

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.subscriptions.data.SubscriptionsFilter
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.ChannelHandle
import com.liskovsoft.youtubeapi.videoinfo.V2.ChannelSession
import com.liskovsoft.youtubeapi.videoinfo.V2.ChannelTabKind
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit read-only comparison of channel entry points; evidence contains shapes and counts. */
class MscChannelNavigationAndroidTest {
    @Test fun channelEntriesAndAdvertisedTabsUseTheSameValidatedSession() = runBlocking(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("mscChannelNavigation") == "1")
        val quick = arguments.getString("channelNavigationQuick") == "1"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stages = JSONArray()
        val shapes = JSONArray()
        val failures = mutableListOf<String>()
        val identity = AtomicReference(RequestContext(language = "en", region = "US", generation = 700_020))
        val base = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (chain.request().url.encodedPath == "/youtubei/v1/browse") {
                    val shape = runCatching {
                        val request = chain.request().body?.let { Buffer().also(it::writeTo).readUtf8() }?.let(::JSONObject)
                        channelShape(JSONObject(response.peekBody(16L * 1024 * 1024).string()), request?.optString("browseId"))
                    }
                        .getOrElse { JSONObject().put("shapeParsed", false) }
                    synchronized(shapes) { shapes.put(shape) }
                }
                response
            }.build()
        val probe = MscLiveNetworkProbe(base,
            arguments.getString("liveProxyHost")?.takeIf(String::isNotBlank),
            arguments.getString("liveProxyPort")?.toIntOrNull() ?: 0,
            allowSignedIn = true) { identity.get() }
        var changedHostSession = false
        try {
            withTimeout(480_000) {
                val anonymous = AccountSession(identity.get())
                val visitor = stage(probe, stages, failures, "anonymous.bootstrap") {
                    probe.client.read { current, http -> loadVisitorSession(current, http).requireValue() }
                }
                if (visitor != null) identity.set(anonymous.installVisitor(visitor))
                if (!quick) compareChannel(probe, stages, failures, "anonymous.public", PUBLIC_CHANNEL, { anonymous })

                val input = File(context.filesDir, "msc-channel-session-input.json")
                val imported = if (arguments.getString("channelSessionInput") == "1" && input.isFile) {
                    try {
                        check(input.length() in 1L..262_144L) { "invalid_test_session_input" }
                        runCatching {
                            val data = JSONObject(input.readText())
                            WebSession(data.getString("cookies"), data.optInt("accountIndex", 0))
                        }.getOrElse { throw IllegalStateException("invalid_test_session_input") }
                    } finally { check(input.delete()) { "test_session_input_cleanup_failed" } }
                } else null
                stages.put(JSONObject().put("stage", "account.input").put("provided", imported != null))
                if (imported != null) {
                    // During validation the probe verifies exactly the candidate headers. Once
                    // installed, every reader captures the host's real validated account session.
                    identity.set(identity.get().anonymous().copy(webSession = imported))
                    MediaSession.initialize(MemoryAuthStore())
                    changedHostSession = true
                    val installed = stage(probe, stages, failures, "account.validate") {
                        probe.client.read { _, http -> MediaSession.completeSignIn(imported, http) }
                    }
                    identity.set(MediaSession.snapshot())
                    if (installed != null && identity.get().signedIn) {
                        if (!quick) compareChannel(probe, stages, failures, "account.public", PUBLIC_CHANNEL, MediaSession::coreSession)
                        val subscriptions = MediaSubscriptionsRepository(probe.client, session = MediaSession::coreSession)
                        val directory = stage(probe, stages, failures, "account.subscriptions") { subscriptions.subscribedChannelsPage(null) }
                        stages.put(JSONObject().put("stage", "account.subscriptionIdentities")
                            .put("count", directory?.channels?.size ?: 0)
                            .put("uc22", directory?.channels?.count { it.channelId.matches(CHANNEL_ID) } ?: 0)
                            .put("other", directory?.channels?.count { !it.channelId.matches(CHANNEL_ID) } ?: 0))
                        directory?.channels?.firstOrNull()?.let {
                            val feed = if (!quick) stage(probe, stages, failures, "account.subscribed.feed") {
                                subscriptions.channelSubscriptions(it, SubscriptionsFilter.All)
                            } else null
                            stages.put(JSONObject().put("stage", "account.subscribed.feedShape")
                                .put("count", feed?.items?.size ?: 0).put("next", feed?.nextKey != null)
                                .put("issuedParamsPresent", !it.subscriptionParams.isNullOrBlank()))
                            feed?.nextKey?.let { cursor -> stage(probe, stages, failures, "account.subscribed.feedNext") {
                                subscriptions.channelSubscriptions(it, SubscriptionsFilter.All, cursor).items.size
                            } }
                            compareChannel(probe, stages, failures, "account.subscribed", it.channelId, MediaSession::coreSession, openingOnly = quick)
                        }
                        if (!quick) {
                            val shorts = MediaShortsRepository(probe.client, session = MediaSession::coreSession)
                            val feed = stage(probe, stages, failures, "account.shorts.feed") { shorts.shorts() }
                            val channelId = feed?.items?.firstOrNull { it.channelId.matches(CHANNEL_ID) }?.channelId
                                ?: feed?.items?.firstOrNull()?.let { item ->
                                    stage(probe, stages, failures, "account.shorts.hydrate") { shorts.hydrate(item.id) }
                                        ?.item?.channelId?.takeIf { id -> id.matches(CHANNEL_ID) }
                                }
                            stages.put(JSONObject().put("stage", "account.shorts.identityShape").put("uc22", channelId != null))
                            if (channelId != null) compareChannel(probe, stages, failures, "account.shorts", channelId, MediaSession::coreSession)
                        }
                    }
                }
            }
        } finally {
            DeviceEvidence.writeJson("msc-channel-navigation.json", JSONObject().put("stages", stages)
                .put("browseShapes", shapes).put("network", probe.report()).toString(2))
            if (changedHostSession) MediaSession.initialize(PreferencesAuthStore(context))
            probe.http.connectionPool.evictAll()
            probe.http.dispatcher.executorService.shutdown()
        }
        assertTrue("Channel read stages failed: ${failures.joinToString()}", failures.isEmpty())
    }

    private suspend fun compareChannel(probe: MscLiveNetworkProbe, stages: JSONArray, failures: MutableList<String>,
        label: String, id: String, session: () -> AccountSession, openingOnly: Boolean = false) {
        stages.put(JSONObject().put("stage", "$label.identityShape").put("uc22", id.matches(CHANNEL_ID))
            .put("handle", id.startsWith("@")))
        val channels = ChannelSession(session())
        val handle = stage(probe, stages, failures, "$label.core.open") {
            probe.client.read { _, http -> channels.open(id, http).requireValue() }
        }
        if (handle != null) {
            stages.put(JSONObject().put("stage", "$label.core.tabs").put("kinds", JSONArray(handle.availableTabs.map { it.name })))
            if (!openingOnly) readCoreTabs(probe, stages, failures, label, handle)
        }
        val repository = MediaChannelRepository(probe.client, MediaPostRepository(probe.client, coreSession = session), session)
        val opened = stage(probe, stages, failures, "$label.repo.open") { repository.channel(id) }
        if (opened != null && !openingOnly) {
            val resolved = opened.profile.channelId
            stage(probe, stages, failures, "$label.repo.videos") { repository.videos(resolved, opened).videos.size }
            stage(probe, stages, failures, "$label.repo.shorts") { repository.shorts(resolved, opened).shorts.size }
            stage(probe, stages, failures, "$label.repo.live") { repository.live(resolved, opened).all.size }
            stage(probe, stages, failures, "$label.repo.playlists") { repository.playlists(resolved, opened).playlists.size }
            if (handle?.availableTabs?.contains(ChannelTabKind.POSTS) == true)
                stage(probe, stages, failures, "$label.repo.posts") { repository.posts(resolved).posts.size }
        }
    }

    private suspend fun readCoreTabs(probe: MscLiveNetworkProbe, stages: JSONArray, failures: MutableList<String>,
        label: String, handle: ChannelHandle) {
        for (kind in handle.availableTabs.filter { it != ChannelTabKind.UNKNOWN }) {
            if (kind == ChannelTabKind.POSTS) stage(probe, stages, failures, "$label.core.POSTS") {
                probe.client.read { _, http -> handle.openPosts(http).requireValue().page.posts.size }
            } else stage(probe, stages, failures, "$label.core.${kind.name}") {
                probe.client.read { _, http -> handle.openTab(kind, http).requireValue().page.items.size }
            }
        }
        stage(probe, stages, failures, "$label.core.search") {
            probe.client.read { _, http -> handle.search("test", http).requireValue().page.items.size }
        }
    }

    private suspend fun <T> stage(probe: MscLiveNetworkProbe, stages: JSONArray, failures: MutableList<String>,
        label: String, operation: suspend () -> T): T? = try {
        probe.sample(label, operation).also { value ->
            stages.put(JSONObject().put("stage", label).put("ok", true).apply { if (value is Int) put("count", value) })
        }
    } catch (failure: Exception) {
        val error = (failure as? MediaException)?.failure
        stages.put(JSONObject().put("stage", label).put("ok", false)
            .put("kind", error?.kind?.name ?: "exception")
            .put("code", error?.code?.takeIf { it.matches(Regex("[a-z][a-z0-9_]{0,79}")) } ?: "unclassified"))
        failures += label
        null
    }

    private fun channelShape(root: JSONObject, requestedId: String?): JSONObject {
        val result = JSONObject().put("shapeParsed", true).put("contents", root.has("contents"))
        val auxiliary = JSONObject()
        val unreadCommands = JSONArray()
        for (family in listOf("onResponseReceivedActions", "onResponseReceivedEndpoints", "onResponseReceivedCommands")) {
            val commands = root.optJSONArray(family) ?: continue
            val names = mutableMapOf<String, Int>()
            for (index in 0 until commands.length()) commands.optJSONObject(index)?.keys()?.forEach { key ->
                if (key.matches(Regex("[A-Za-z]{1,80}(Action|Endpoint|Command)"))) names[key] = (names[key] ?: 0) + 1
                if (key == "resetChannelUnreadCountCommand") {
                    val payload = commands.optJSONObject(index)?.optJSONObject(key)
                    val fields = JSONObject()
                    payload?.keys()?.forEach { field ->
                        if (field.matches(Regex("[A-Za-z]{1,80}"))) fields.put(field, when (payload.opt(field)) {
                            is JSONObject -> "object"
                            is JSONArray -> "array"
                            is String -> "string"
                            is Boolean -> "boolean"
                            is Number -> "number"
                            else -> "null"
                        })
                    }
                    unreadCommands.put(JSONObject().put("fields", fields)
                        .put("channelIdMatchesRequest", requestedId != null && payload?.opt("channelId") == requestedId))
                }
            }
            auxiliary.put(family, JSONObject(names as Map<*, *>))
        }
        result.put("auxiliary", auxiliary)
        if (unreadCommands.length() > 0) result.put("unreadCommands", unreadCommands)
        val contents = root.optJSONObject("contents")
        val layout = contents?.optJSONObject("twoColumnBrowseResultsRenderer")
            ?: contents?.optJSONObject("singleColumnBrowseResultsRenderer")
        val tabs = layout?.optJSONArray("tabs")
        val tabShapes = JSONArray()
        if (tabs != null) for (index in 0 until tabs.length()) {
            val wrapper = tabs.optJSONObject(index) ?: continue
            val tab = wrapper.optJSONObject("tabRenderer") ?: wrapper.optJSONObject("expandableTabRenderer") ?: continue
            val command = tab.optJSONObject("endpoint") ?: tab.optJSONObject("navigationEndpoint") ?: tab.optJSONObject("serviceEndpoint")
            val kinds = JSONArray()
            command?.keys()?.forEach { key -> if (key.matches(Regex("[A-Za-z]{1,80}(Endpoint|Command)"))) kinds.put(key) }
            val browse = command?.optJSONObject("browseEndpoint")
            tabShapes.put(JSONObject().put("selected", tab.optBoolean("selected"))
                .put("identifierPresent", tab.has("tabIdentifier")).put("commands", kinds)
                .put("browseIdPresent", browse?.has("browseId") == true).put("paramsPresent", browse?.has("params") == true))
        }
        return result.put("tabs", tabShapes)
    }

    companion object {
        private const val PUBLIC_CHANNEL = "UC_x5XG1OV2P6uZZ5FSM9Ttw"
        private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")
    }
}
