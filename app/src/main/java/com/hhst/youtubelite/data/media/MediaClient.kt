package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.BuildConfig
import com.hhst.youtubelite.core.YoutubeResponseCompression
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionReply
import com.liskovsoft.youtubeapi.videoinfo.V2.CommentActionReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.PlaylistActionReply
import com.liskovsoft.youtubeapi.videoinfo.V2.ReadResult
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.transportError
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.UnknownHostException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

open class MediaException(failure: RequestError) : RequestException(failure)

/** A mutation response was received, while a required follow-up remains incomplete. */
internal class PartialActionException(failure: RequestError, val acknowledgement: ActionReply) : MediaException(failure)

fun <T> ReadResult<T>.requireValue(): T {
    val result = value
    if (ok && result != null) return result
    val failure = error ?: RequestError(RequestFailure.PARSE, "missing_response")
    val acknowledgement = when (result) {
        is ActionReply -> result
        is CommentActionReply -> result.action
        is PlaylistActionReply -> result.action
        else -> null
    }
    if (acknowledgement != null) throw PartialActionException(failure, acknowledgement)
    throw MediaException(failure)
}

internal fun ActionReply.requireConfirmation() {
    if (!confirmed) throw UnconfirmedActionException(httpStatus,
        metadata + mapOf("response_shape" to responseShape.orEmpty()))
}

/** Runs synchronous core operations off the main thread and cancels their HTTP calls together. */
class MediaClient private constructor(
    http: OkHttpClient,
    private val context: () -> RequestContext,
    private val singleAttemptWrites: Boolean,
    interpreterHttp: OkHttpClient,
) {
    constructor(http: OkHttpClient, context: () -> RequestContext = { RequestContext() }) : this(http, context, false, http)

    constructor(http: OkHttpClient, interpreterHttp: OkHttpClient, context: () -> RequestContext = { RequestContext() }) :
        this(http, context, false, interpreterHttp)

    private val interpreterHttp = YoutubeResponseCompression.install(interpreterHttp).newBuilder()
        .retryOnConnectionFailure(true).followRedirects(false).followSslRedirects(false).build()

    private val http = YoutubeResponseCompression.install(http).newBuilder()
        .followRedirects(false).followSslRedirects(false).build()
    private val writer by lazy { forWrites() }
    private val admission = if (singleAttemptWrites) pendingWrites else pendingReads
    private val workers = if (singleAttemptWrites) writeWorkers else readWorkers
    internal val desiredStateWrites by lazy { DesiredStateWriteRecovery(this) }
    internal val readCache = MediaReadCache()

    /** Each HTTP attempt is one-shot; an ambiguous sent mutation is never replayed here. */
    fun forWrites(): MediaClient = if (singleAttemptWrites) this else
        MediaClient(http.newBuilder().retryOnConnectionFailure(false).build(), context, true, interpreterHttp)

    /** Current in-memory session snapshot without consuming a transport worker. */
    internal fun currentContext(): RequestContext = context()

    /**
     * Generation-bound transport for post-confirmation background tasks (e.g. deferred BotGuard
     * attestation) that must outlive the foreground write coroutine without leaking across sessions.
     */
    internal fun detachedTransport(generation: Long): HttpClient {
        val captured = currentContext()
        val cancelled = AtomicBoolean(false)
        val calls = Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
        return object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply {
                if (captured.generation != generation || context().generation != generation)
                    throw MediaException(RequestError(RequestFailure.AUTH, "session_changed"))
                return executeRequest(request, captured, cancelled, calls)
            }
        }
    }

    /** Preparation, mutation and optional readback share one session and cancellation lifetime. */
    suspend fun <T> write(block: (RequestContext, HttpClient) -> T): T = write({ true }, block)

    suspend fun <T> write(
        invalidateKeys: ((String) -> Boolean)?,
        block: (RequestContext, HttpClient) -> T,
    ): T = writer.read(block).also {
        invalidateKeys?.let(readCache::invalidate)
    }

    /** A business retry keeps its first identity while each HTTP attempt remains one-shot. */
    internal suspend fun <T> writeInSession(session: RequestContext,
        invalidateKeys: ((String) -> Boolean)? = { true }, block: (RequestContext, HttpClient) -> T): T =
        writer.requestInSession(session, block).also {
            invalidateKeys?.let(readCache::invalidate)
        }

    /** Short-TTL session-scoped memory cache with Single-Flight coalescing for idempotent reads. */
    internal suspend fun <T> readCached(cacheKey: String, ttlMs: Long = 15_000L, loader: suspend () -> T): T {
        val current = currentContext()
        val scope = "${current.accountId.orEmpty()}:${current.onBehalfOfUser.orEmpty()}:${current.language}:${current.region}"
        return readCache.getOrLoad(
            generation = current.generation,
            scope = scope,
            key = cacheKey,
            ttlMs = ttlMs,
            bypass = MediaSession.privateBrowsing(),
            loader = loader,
        )
    }

    /** Local publication has no HTTP work and must not wait behind unrelated network calls. */
    internal suspend fun <T> publishInSession(session: RequestContext, block: () -> T): T =
        withContext(Dispatchers.Default) {
            currentCoroutineContext().ensureActive()
            if (session.generation != context().generation)
                throw MediaException(RequestError(RequestFailure.AUTH, "session_changed"))
            val value = block()
            currentCoroutineContext().ensureActive()
            if (session.generation != context().generation)
                throw MediaException(RequestError(RequestFailure.AUTH, "session_changed"))
            value
        }

    suspend fun <T> read(block: (RequestContext, HttpClient) -> T): T = requestInSession(null, block)

    /** Optional card repair must leave workers available for navigation and writes. */
    suspend fun <T> readBackground(block: (RequestContext, HttpClient) -> T): T = backgroundReads.withPermit {
        read(block)
    }

    suspend fun <T> readBackgroundIdempotent(block: (RequestContext, HttpClient) -> T): T = backgroundReads.withPermit {
        readIdempotent(block)
    }

    internal fun isRetryableTransport(error: RequestError): Boolean =
        error.kind == RequestFailure.TRANSPORT && error.code in RETRYABLE_TRANSPORT_CODES

    /**
     * One bounded retry for idempotent GET-shaped reads on network-shaped transport errors only;
     * cancellation, auth, HTTP status and parse failures never retry; a session change aborts
     * via the generation check.
     */
    suspend fun <T> readIdempotent(block: (RequestContext, HttpClient) -> T): T {
        var session: RequestContext? = null
        return try {
            read { context, http ->
                // Capture identity on first worker admission; a capture-only task would queue behind slow reads.
                session = context
                block(context, http)
            }
        } catch (error: MediaException) {
            // Pre-capture failures stay single-attempt; a retry is bound to the captured identity.
            val captured = session ?: throw error
            if (!isRetryableTransport(error.failure)) throw error
            delay(RETRY_DELAY_MS)
            requestInSession(captured, block)
        }
    }

    suspend fun <A, B> readTogether(
        first: (RequestContext, HttpClient) -> A,
        second: (RequestContext, HttpClient) -> B,
    ): Pair<A, B> = readTogether(first, second) { value, _ -> value }

    internal suspend fun <A, B, C> readTogether(
        first: (RequestContext, HttpClient) -> A,
        second: (RequestContext, HttpClient) -> B,
        awaitFirst: suspend (A, RequestContext) -> C,
    ): Pair<C, B> = coroutineScope {
        val session = CompletableDeferred<RequestContext>()
        val other = async { requestInSession(session.await(), second) }
        val value = read { context, http ->
            // The first worker starts the request as soon as it captures the shared identity.
            session.complete(context)
            first(context, http) to context
        }
        awaitFirst(value.first, value.second) to other.await()
    }

    internal suspend fun <T> requestInSession(session: RequestContext?, block: (RequestContext, HttpClient) -> T): T =
        admission.withPermit { execute(session, block) }

    private suspend fun <T> execute(captured: RequestContext?, block: (RequestContext, HttpClient) -> T): T = suspendCancellableCoroutine { continuation ->
        val cancelled = AtomicBoolean(false)
        val calls = Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
        val future = workers.submit {
            try {
                // Capture the current validated identity when the worker is admitted.
                val current = context()
                val session = captured ?: current
                if (session.generation != current.generation)
                    throw MediaException(RequestError(RequestFailure.AUTH, "session_changed"))
                val transport = object : HttpClient {
                    override fun execute(request: HttpRequest) = executeRequest(request, session, cancelled, calls)
                }
                val value = try {
                    block(session, transport)
                } catch (error: IOException) {
                    // Raw IO inside the read logic (not deliberate protocol errors) normalizes into MediaException.
                    if (error is MediaException) throw error
                    throw MediaException(transportError(error))
                }
                if (session.generation != context().generation) throw MediaException(RequestError(RequestFailure.AUTH, "session_changed"))
                if (continuation.isActive) continuation.resume(value)
            } catch (error: Throwable) {
                if (error is VirtualMachineError) throw error
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }
        continuation.invokeOnCancellation {
            cancelled.set(true)
            calls.forEach(Call::cancel)
            future.cancel(true)
            workers.remove(future as Runnable)
        }
    }

    private fun executeRequest(
        request: HttpRequest,
        session: RequestContext,
        cancelled: AtomicBoolean,
        calls: MutableSet<Call>,
    ): HttpReply {
        var recoveries = 0
        while (true) {
            if (cancelled.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
            val current = context()
            if (session.generation != current.generation)
                throw MediaException(RequestError(RequestFailure.AUTH, "session_changed"))
            val builder = Request.Builder().url(request.url)
            request.headers.forEach { (name, value) -> builder.header(name, value) }
            val bodyStarted = AtomicBoolean(false)
            val body = if (request.method == "POST") request.body.toRequestBody(
                (request.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
                    ?: "application/json").toMediaType()).let { delegate ->
                if (!singleAttemptWrites) delegate else object : RequestBody() {
                    override fun contentType() = delegate.contentType()
                    override fun contentLength() = delegate.contentLength()
                    // Also prevents OkHttp's 503 Retry-After: 0 follow-up.
                    override fun isOneShot() = true
                    override fun writeTo(sink: BufferedSink) {
                        bodyStarted.set(true)
                        delegate.writeTo(sink)
                    }
                }
            } else null
            val transport = if (ActionInterpreterHttp.eligible(request)) interpreterHttp else http
            val call = transport.newCall(builder.method(request.method, body).build())
            calls.add(call)
            if (cancelled.get()) call.cancel()
            try {
                val reply = call.execute().use { response ->
                    if (cancelled.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
                    val source = response.body?.source()
                    if (source != null && source.request(MAX_RESPONSE_BYTES + 1) && source.buffer.size > MAX_RESPONSE_BYTES)
                        throw MediaException(RequestError(RequestFailure.PARSE, "response_too_large"))
                    val headers = response.headers.toMap().toMutableMap()
                    response.headers.values("Set-Cookie").takeIf { it.isNotEmpty() }?.let {
                        headers.keys.removeAll { name -> name.equals("Set-Cookie", true) }
                        headers["Set-Cookie"] = it.joinToString(", ")
                    }
                    HttpReply(response.code, source?.readUtf8().orEmpty(), headers)
                }
                // A body may finish after the caller timed out or switched identity;
                // do not let the parser publish that retired response.
                if (cancelled.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
                if (session.generation != context().generation)
                    throw MediaException(RequestError(RequestFailure.AUTH, "session_changed"))
                if (cancelled.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
                return reply
            } catch (error: IOException) {
                // Exception class plus untouched body prove no mutation was delivered; unknown IO and sent bodies stay one-shot.
                val unsentConnectionFailure = error is UnknownHostException || error is ConnectException ||
                    error is NoRouteToHostException || error is PortUnreachableException
                if (!singleAttemptWrites || body == null || bodyStarted.get() || recoveries > 0 || !unsentConnectionFailure)
                    throw error
                recoveries++
            } finally {
                calls.remove(call)
            }
        }
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024
        const val RETRY_DELAY_MS = 250L

        // Network-shaped transport codes only; protocol-level failures and cancellation stay single-attempt.
        val RETRYABLE_TRANSPORT_CODES = setOf(
            "transport_dns", "transport_connect", "transport_tls", "transport_timeout",
            "transport_unreachable", "transport_socket", "transport_io")

        // Admission suspends callers before submission. Artwork and metadata repair
        // share the read pool. Stalled reads cannot spend a mutation's readback budget.
        val backgroundReads = Semaphore(2)
        val pendingReads = Semaphore(20)
        val pendingWrites = Semaphore(8)
        val readWorkers = workerPool("media-read", 8)
        val writeWorkers = workerPool("media-write", 4)

        fun workerPool(name: String, size: Int) = ThreadPoolExecutor(size, size, 30L, TimeUnit.SECONDS,
            LinkedBlockingQueue(), { task -> Thread(task, name).apply { isDaemon = true } })
    }
}

/** Instrumentation opts into fixtures before Application creation; normal launches use the service. */
object ContentSource {
    @Volatile var fixtures: Boolean = false
    internal val fixtureCatalog: FixtureCatalog? by lazy {
        if (!BuildConfig.DEBUG) null else runCatching {
            Class.forName("com.hhst.youtubelite.data.media.DebugFixtureCatalog")
                .getDeclaredConstructor().newInstance() as? FixtureCatalog
        }.getOrNull()
    }
}
