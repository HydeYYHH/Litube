package com.hhst.youtubelite.extractor

import com.hhst.youtubelite.data.media.SharedWatchReads
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.extension.PrefStore
import com.liskovsoft.youtubeapi.videoinfo.V2.ClientQueueKey
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.PlaybackForm
import com.liskovsoft.youtubeapi.videoinfo.V2.PlaybackPreference
import com.liskovsoft.youtubeapi.videoinfo.V2.PlaybackLoad
import com.liskovsoft.youtubeapi.videoinfo.V2.PlaybackSession
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerAccessRestriction
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerChallenge
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerChallengeRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerClient
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerClientQueues
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerFormat
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerLoadAttempt
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerScript
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerScriptProvider
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerSolver
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerToken
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerTokenProvider
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerTokenRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.ReadResult
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.SignIn
import com.liskovsoft.youtubeapi.videoinfo.V2.TokenPurpose
import com.liskovsoft.youtubeapi.videoinfo.V2.loadWatch
import com.liskovsoft.youtubeapi.videoinfo.V2.playerUserAgent
import com.liskovsoft.youtubeapi.videoinfo.V2.transportError
import java.io.IOException

/** Adapters publish the active task through a thread-local so the synchronous core path stays cancellable and diagnostics stay bound. */
class MscPlayback(
    private val solver: SignatureSolver,
    private val tokens: PoTokenMinter,
    private val identity: () -> RequestContext = { RequestContext() },
    private val sharedWatchReads: SharedWatchReads? = null,
    private val clientOrderStore: PrefStore? = null,
) {
    private class Task(var context: ExtractionContext, val videoId: String) {
        val attempts = mutableListOf<PlayerLoadAttempt>()
        fun webContext(): ExtractionContext = context.withWebConfiguration().also { context = it }
    }

    private val active = InheritableThreadLocal<Task?>()
    private val transport = HttpClientBridge()
    private val clientQueues = PlayerClientQueues(
        vodFirst = PlayerClient.VISIONOS,
        onChange = { key, order -> persistQueueOrder(key, order) },
        liveFirst = PlayerClient.VISIONOS,
    ).also { restoreQueueOrders(it) }

    private fun queueStoreKey(key: ClientQueueKey) = "perf:client_queue:${key.signIn.name}:${key.form.name}"

    private fun persistQueueOrder(key: ClientQueueKey, order: List<PlayerClient>) {
        val store = clientOrderStore ?: return
        val encoded = "${System.currentTimeMillis()}|${order.joinToString(",") { it.name }}"
        runCatching { store.putString(queueStoreKey(key), encoded) }
    }

    private fun restoreQueueOrders(queues: PlayerClientQueues) {
        val store = clientOrderStore ?: return
        val now = System.currentTimeMillis()
        val restored = HashMap<ClientQueueKey, List<PlayerClient>>()
        for (signIn in SignIn.entries) for (form in PlaybackForm.entries) {
            val key = ClientQueueKey(signIn, form)
            val raw = store.getString(queueStoreKey(key), "").takeIf { it.isNotBlank() } ?: continue
            val parts = raw.split('|', limit = 2)
            val savedAt = parts.getOrNull(0)?.toLongOrNull() ?: continue
            if (now - savedAt > CLIENT_ORDER_TTL_MS) continue
            val clients = parts.getOrNull(1).orEmpty().split(',')
                .mapNotNull { name -> PlayerClient.entries.firstOrNull { it.name == name } }
            if (clients.isNotEmpty()) restored[key] = clients
        }
        if (restored.isNotEmpty()) queues.restore(restored)
    }

    val session: PlaybackSession = PlaybackSession(
        http = transport,
        solver = SolverAdapter(),
        tokens = TokenAdapter(),
        scripts = ScriptProvider(),
        // Keep account-bearing clients in the same fallback queue: content that needs them still resolves with the original account context.
        queues = clientQueues,
        onAttempt = { attempt ->
            active.get()?.let { task ->
                task.attempts += attempt
                task.context.diagnostics.event("player-response", mapClient(attempt.client).name,
                    "${PlaybackDiagnosticCodes.status(attempt.status)}:${PlaybackDiagnosticCodes.code(attempt.error?.code)}",
                    attempt.elapsedMs, attempt.error?.status ?: 0)
                task.context.diagnostics.event("player-failure", mapClient(attempt.client).name,
                    "${attempt.error?.kind?.name ?: "NONE"}:${PlaybackDiagnosticCodes.code(attempt.error?.code)}:${PlaybackDiagnosticCodes.cause(attempt.error?.cause)}",
                    0, attempt.error?.status ?: 0)
            }
        },
    )

    class Resolved(val metadata: Metadata, val stream: Stream)

    fun resolve(videoId: String, context: ExtractionContext, demand: PlaybackDemand?, fresh: Boolean,
                deferred: Set<StreamClient>): Resolved {
        val task = Task(context, videoId)
        withTask(task) {
            // The demand gates acceptance, never caps selection: local track selection pins quality from the whole returned pool.
            val preference = PlaybackPreference(
                maxHeight = Int.MAX_VALUE,
                audioId = demand?.audioTrack?.takeIf { it.isNotBlank() },
                audioOnly = demand?.audioOnly == true,
                videoCodecs = demand?.videoCodecPrefixes ?: emptySet(),
                allowSabr = false,
            )
            val request = requestContext(context)
            val detailsProducer = sharedWatchReads?.beginPlayerDetails(videoId, request)
            try {
            fun failure(error: RequestError) = PlaybackResolutionException(error, PlaybackResolutionDiagnostics(
                if (request.signedIn) "AUTHENTICATED" else "ANONYMOUS",
                task.context.session.configurationSource, task.context.session.networkGeneration, task.attempts.takeLast(12)))
            fun load(): ReadResult<PlaybackLoad> {
                val started = System.nanoTime()
                try {
                    return session.load(videoId, request, preference, fresh = fresh,
                        includeMuxedFloor = context.catalog || fresh, deferred = deferred.map(::toPlayerClient).toSet(),
                        cacheNamespace = playbackCacheNamespace(context))
                } finally {
                    context.diagnostics.event("playback-load", "MSC", "COMPLETE",
                        (System.nanoTime() - started) / 1_000_000, 0)
                }
            }
            var loaded = load()
            context.check()
            if (!fresh && loaded.error?.kind == RequestFailure.CANCELLED && task.attempts.isEmpty()) {
                // A cancelled speculative owner must not cancel this still-current foreground task.
                context.diagnostics.event("stream-shared-owner", "MSC", "CANCELLED_RESTART", 0, 0)
                loaded = load()
                context.check()
            }
            if (!loaded.ok) throw failure(
                loaded.error ?: RequestError(RequestFailure.UNSUPPORTED, "no_playable_source"))
            val value = loaded.value!!
            val answer = value.answer ?: throw failure(
                loaded.error ?: RequestError(RequestFailure.UNSUPPORTED, "no_playable_source"))
            sharedWatchReads?.completePlayerDetails(detailsProducer, answer.details)
            if (answer.muxedFormats.none { !it.url.isNullOrBlank() } &&
                answer.adaptiveFormats.none { !it.url.isNullOrBlank() } &&
                answer.hlsUrl.isNullOrBlank() && answer.dashUrl.isNullOrBlank()
            ) {
                // Only a SABR stream remained; the local engine cannot consume it yet.
                throw failure(
                    RequestError(RequestFailure.UNSUPPORTED, "sabr_only", detail = answer.status))
            }
            // Cached loads may skip the script adapter that normally prepares this identity.
            if (value.client !in setOf(PlayerClient.VISIONOS, PlayerClient.ANDROID_VR)) task.webContext()
            val mapStarted = System.nanoTime()
            val stream = mapStream(value, task.context)
            context.diagnostics.event("stream-map", "MSC", "COMPLETE",
                (System.nanoTime() - mapStarted) / 1_000_000, 0)
            // A playable fallback (notably muxed HLS) can omit the audio catalog; catalog probes never block startup.
            if (context.catalog && !answer.live && (preference.audioOnly || stream.namedAudioTracks() < 2)) {
                val alternate = if (value.client == PlayerClient.VISIONOS) PlayerClient.WEB_SAFARI else PlayerClient.VISIONOS
                val supplement = session.load(videoId, request, preference, fresh = false,
                    excluded = PlayerClient.entries.filter { it != alternate }.toSet(), includeMuxedFloor = false,
                    cacheNamespace = playbackCacheNamespace(context))
                supplement.value?.takeIf { supplement.ok && it.answer?.live == false }?.let {
                    val extra = mapStream(it, task.context)
                    stream.formats = (stream.formats + extra.formats).distinctBy { format -> format.url }
                }
            }
            return Resolved(mapMetadata(videoId, answer), stream)
            } finally {
                sharedWatchReads?.abandonPlayerDetails(detailsProducer)
            }
        }
    }

    private fun Stream.namedAudioTracks(): Int = formats.filter { it.audioOnly }
        .mapNotNull { it.audioTrackId ?: it.audioLocale ?: it.audioTrackName }.distinct().size

    private fun playbackCacheNamespace(context: ExtractionContext): String =
        "${context.session.key}:${context.session.networkGeneration}"

    fun chapters(videoId: String, context: ExtractionContext): List<Chapter> {
        withTask(Task(context, videoId)) {
            context.check()
            // Share the app's Watch read without the player's supplemental visitor identity.
            val requestContext = context.session.requestContext ?: identity()
            context.check()
            val watched = sharedWatchReads?.read(videoId, requestContext, transport, fresh = false, load = { id, ctx, http -> loadWatch(id, ctx, http = http) })
                ?: loadWatch(videoId, requestContext, http = transport)
            if (!watched.ok) return emptyList()
            return watched.value!!.chapters.map {
                Chapter(it.title.orEmpty(), (it.startMs / 1000).toInt(), it.thumbnail)
            }
        }
    }

    private inline fun <T> withTask(task: Task, block: () -> T): T {
        val previous = active.get()
        active.set(task)
        try {
            return block()
        } finally {
            active.set(previous)
        }
    }

    fun requestContext(context: ExtractionContext): RequestContext {
        context.check()
        val account = context.session.requestContext ?: identity()
        context.check()
        val sessionSnapshot = context.session
        return account.copy(
            visitor = account.visitor ?: sessionSnapshot.visitorData.takeIf { sessionSnapshot.account == WebAccount.ANONYMOUS || account.signedIn },
        )
    }

    private inner class HttpClientBridge : HttpClient {
        override fun execute(request: HttpRequest): HttpReply {
            val task = active.get() ?: throw IOException("playback_bridge_idle")
            val context = task.context
            val headers = request.headers.toMutableMap().apply {
                // WEB tokens are minted under the captured browser identity; do not pair a desktop-UA /player with a different media-read UA.
                if (get("User-Agent") == playerUserAgent(PlayerClient.WEB)) {
                    put("User-Agent", StreamClient.WEB.userAgent(context.session))
                }
            }.mapValues { listOf(it.value) }
            val response = if (request.method == "POST")
                context.post(request.url, headers, request.body.toByteArray())
            else context.get(request.url, headers)
            return HttpReply(response.responseCode, response.responseBody,
                response.responseHeaders.mapValues { it.value.joinToString(", ") })
        }
    }

    internal inner class SolverAdapter : PlayerSolver {
        override fun solve(request: PlayerChallengeRequest): PlayerChallenge {
            val task = active.get() ?: throw IOException("playback_bridge_idle")
            val solved = solver.solve(request.script.url, request.signatures, request.throttles, task.context)
            return PlayerChallenge(solved.signatures, solved.throttles)
        }
    }

    internal inner class TokenAdapter : PlayerTokenProvider {
        override fun token(request: PlayerTokenRequest): PlayerToken? {
            val task = active.get() ?: return null
            val client = mapClient(request.client)
            if (!client.webTokens) return null
            val started = System.nanoTime()
            var outcome = "UNAVAILABLE"
            try {
                val context = task.webContext()
                val purpose = when (request.purpose) {
                    TokenPurpose.PLAYER -> PoTokenMinter.Purpose.PLAYER
                    TokenPurpose.MEDIA -> PoTokenMinter.Purpose.GVS
                    TokenPurpose.SUBTITLE -> PoTokenMinter.Purpose.SUBS
                }
                // Media tokens use the player request's identity; player and subtitle tokens bind to the video.
                val video = purpose != PoTokenMinter.Purpose.GVS || context.session.videoBoundGvs
                val binding = when {
                    video -> PoTokenMinter.Binding.VIDEO
                    context.session.account == WebAccount.ANONYMOUS -> PoTokenMinter.Binding.VISITOR
                    else -> PoTokenMinter.Binding.DATA_SYNC
                }
                val identifier = when (binding) {
                    PoTokenMinter.Binding.VIDEO -> task.videoId
                    PoTokenMinter.Binding.VISITOR -> request.context.visitor ?: context.session.visitorData
                    PoTokenMinter.Binding.DATA_SYNC -> context.session.dataSyncId
                } ?: return null
                if (identifier.isBlank()) return null
                val minted = try {
                    tokens.mint(PoTokenMinter.TokenRequest(purpose, client, MediaProtocol.HTTPS,
                        binding, identifier, context.session.scope()), context)
                } catch (_: IOException) {
                    outcome = "IO"
                    AppLog.event(AppLog.Category.EXTRACTOR, "po_token_unavailable",
                        mapOf("purpose" to purpose.name, "client" to client.name))
                    return null
                }
                outcome = "MINTED"
                return PlayerToken(minted.value, minted.expiresAtMillis)
            } catch (failure: Throwable) {
                outcome = "FAILED"
                throw failure
            } finally {
                task.context.diagnostics.event("token-attempt", client.name, "${request.purpose}:$outcome",
                    (System.nanoTime() - started) / 1_000_000, 0)
            }
        }
    }

    internal inner class ScriptProvider : PlayerScriptProvider {
        override fun cacheKey(videoId: String, context: RequestContext): String? =
            active.get()?.context?.session?.let { it.playerUrl ?: it.key.takeIf { _ -> it.nativeBootstrap } }

        override fun script(videoId: String, context: RequestContext, fresh: Boolean): ReadResult<PlayerScript> {
            val task = active.get()
                ?: return ReadResult(error = RequestError(RequestFailure.TRANSPORT, "playback_bridge_idle"))
            val web = task.webContext()
            val playerUrl = web.session.playerUrl
                ?: return ReadResult(error = RequestError(RequestFailure.TRANSPORT, "missing_player_script"))
            return try {
                val source = solver.playerScript(playerUrl, web)
                if (source.isBlank()) ReadResult(error = RequestError(RequestFailure.TRANSPORT, "empty_player_script"))
                else ReadResult(PlayerScript(playerUrl, source))
            } catch (failure: IOException) {
                ReadResult(error = transportError(failure))
            }
        }
    }

    companion object {
        private const val CLIENT_ORDER_TTL_MS = 30 * 60_000L
        fun mapClient(client: PlayerClient): StreamClient = when (client) {
            PlayerClient.VISIONOS -> StreamClient.VISIONOS
            PlayerClient.WEB -> StreamClient.WEB
            PlayerClient.WEB_EMBED -> StreamClient.WEB_EMBED
            PlayerClient.WEB_SAFARI -> StreamClient.WEB_SAFARI
            PlayerClient.TV -> StreamClient.TV
            PlayerClient.TV_TIZEN -> StreamClient.TV_TIZEN
            PlayerClient.ANDROID_VR -> StreamClient.ANDROID_VR
        }

        fun toPlayerClient(client: StreamClient): PlayerClient = when (client) {
            StreamClient.VISIONOS -> PlayerClient.VISIONOS
            StreamClient.WEB -> PlayerClient.WEB
            StreamClient.WEB_EMBED -> PlayerClient.WEB_EMBED
            StreamClient.WEB_SAFARI -> PlayerClient.WEB_SAFARI
            StreamClient.TV -> PlayerClient.TV
            StreamClient.TV_TIZEN -> PlayerClient.TV_TIZEN
            StreamClient.ANDROID_VR -> PlayerClient.ANDROID_VR
        }

        /** Audio-track semantics from the `xtags` chain parameter, falling back to track flags. */
        fun audioTrackType(format: PlayerFormat): String? {
            format.url?.let { url ->
                urlParameter("xtags", url)?.let { xtags ->
                    for (part in xtags.split(':')) {
                        val kv = part.split('=', limit = 2)
                        if (kv.size == 2 && kv[0] == "acont") return kv[1].substringBefore('-')
                    }
                }
            }
            return when {
                format.audioTrack?.isDefault == true -> "original"
                format.audioTrack?.autoDubbed == true -> "dubbed"
                else -> null
            }
        }

        internal fun urlParameter(name: String, url: String): String? =
            url.substringBefore('#').substringAfter('?', "").split('&')
                .firstOrNull { it.substringBefore('=') == name }?.substringAfter('=', "")
    }
}

/** Core resolution failure with its protocol-level error, for recovery classification. */
class PlaybackResolutionException(val error: RequestError, val diagnostics: PlaybackResolutionDiagnostics? = null) :
    IOException("${error.kind.name}:${error.code}") {
    /** Evaluated only after the normal client queue failed, including authorized fallbacks. */
    val paymentRequired: Boolean get() {
        val attempts = diagnostics?.attempts.orEmpty()
        if (error.kind != RequestFailure.UNSUPPORTED || attempts.any {
                it.status == "OK" || it.error?.kind == RequestFailure.AUTH || it.error?.status in listOf(401, 403)
            }) return false
        val paid = attempts.filter { it.restriction == PlayerAccessRestriction.PAYMENT_REQUIRED }
        val login = attempts.filter { it.restriction == PlayerAccessRestriction.LOGIN_REQUIRED }
        // An authenticated denial can establish payment even when an anonymous client asked for age/sign-in verification; a real auth failure cannot.
        return login.none { it.authenticated } &&
            (paid.any { it.authenticated } || (paid.isNotEmpty() && login.isEmpty()))
    }
}

data class PlaybackResolutionDiagnostics(val accountState: String, val configurationSource: String,
    val networkGeneration: Long, val attempts: List<PlayerLoadAttempt>)
