package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerDetails
import com.liskovsoft.youtubeapi.videoinfo.V2.ReadResult
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.WatchPage
import com.liskovsoft.youtubeapi.videoinfo.V2.ledgerScope
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Coalesces equivalent Watch reads: identical keys share one in-flight response; completed responses serve only non-fresh callers within a short window;
 * different identities never share. Coroutine consumers release their worker before awaiting an equivalent read.
 */
class SharedWatchReads(
    private val maxAgeMs: Long = 15_000L,
    private val maxEntries: Int = 8,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Key(val identity: String, val videoId: String, val language: String, val region: String,
        val visitor: String?, val visitorCookie: String?, val webIdentity: String?)

    private data class Cached(val result: ReadResult<WatchPage>, val completedAt: Long)
    internal data class DetailsKey(val identity: String, val videoId: String, val language: String,
        val region: String, val generation: Long, val credentials: String?)
    private data class CachedDetails(val details: PlayerDetails, val publishedAt: Long)
    internal class DetailsFlight(val key: DetailsKey, val epoch: Long) {
        val response = CompletableDeferred<PlayerDetails?>()
    }
    internal class DetailsProducer(val flight: DetailsFlight, val owner: Boolean)
    internal sealed interface PreparedDetails {
        data class Ready(val value: PlayerDetails?) : PreparedDetails
        data class Waiting(val response: CompletableDeferred<PlayerDetails?>) : PreparedDetails
    }

    private val lock = Any()
    private val cache = LinkedHashMap<Key, Cached>(maxEntries, 0.75f, true)
    private val inFlight = HashMap<Key, CompletableDeferred<ReadResult<WatchPage>>>()
    private val detailsCache = LinkedHashMap<DetailsKey, CachedDetails>(16, 0.75f, true)
    private val detailsFlights = HashMap<DetailsKey, DetailsFlight>()
    private var detailsEpoch = 0L

    init {
        require(maxEntries > 0)
        require(maxAgeMs >= 0)
    }

    /** First caller loads on its own transport; a joiner whose owner failed becomes the new owner. */
    fun read(
        videoId: String,
        context: RequestContext,
        http: HttpClient,
        fresh: Boolean,
        load: (String, RequestContext, HttpClient) -> ReadResult<WatchPage>,
    ): ReadResult<WatchPage> {
        while (true) {
            when (val pending = prepare(videoId, context, http, fresh, load)) {
                is Prepared.Ready -> return pending.result
                is Prepared.Joined -> try {
                    return runBlocking { pending.response.await() }
                } catch (_: CancellationException) {
                    // An abandoned owner can be replaced without reusing its transport.
                }
            }
        }
    }

    internal sealed interface Prepared {
        data class Ready(val result: ReadResult<WatchPage>) : Prepared
        data class Joined(val response: CompletableDeferred<ReadResult<WatchPage>>) : Prepared
    }

    internal suspend fun await(
        first: Prepared,
        retry: suspend () -> Prepared,
        validate: suspend () -> Unit,
    ): ReadResult<WatchPage> {
        var pending = first
        while (true) {
            when (val current = pending) {
                is Prepared.Ready -> return current.result
                is Prepared.Joined -> try {
                    val result = current.response.await()
                    validate()
                    return result
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    pending = retry()
                }
            }
        }
    }

    private fun watchKey(videoId: String, context: RequestContext): Key {
        // Cookie rotation changes the request even when the selected account is unchanged.
        val web = context.webSession?.takeIf { it.signedIn }
        val webIdentity = web?.let {
            MessageDigest.getInstance("SHA-256").digest(it.cookies.toByteArray(Charsets.UTF_8))
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 255) } + ":" + it.accountIndex
        }
        return Key(context.ledgerScope(), videoId, context.language, context.region,
            context.visitor, context.visitorCookie?.takeIf { !context.signedIn }, webIdentity)
    }

    /** Joins an identical in-flight Watch read or reuses one completed within [windowMs]. */
    internal fun joinOrRecent(videoId: String, context: RequestContext, windowMs: Long = 3_000L): Prepared? {
        val key = watchKey(videoId, context)
        synchronized(lock) {
            inFlight[key]?.let { return Prepared.Joined(it) }
            cache[key]?.takeIf { clock() - it.completedAt < windowMs }?.let { return Prepared.Ready(it.result) }
            return null
        }
    }

    internal fun prepare(
        videoId: String,
        context: RequestContext,
        http: HttpClient,
        fresh: Boolean,
        load: (String, RequestContext, HttpClient) -> ReadResult<WatchPage>,
    ): Prepared {
        val key = watchKey(videoId, context)
        val deferred: CompletableDeferred<ReadResult<WatchPage>>
        val owner: Boolean
        synchronized(lock) {
            if (!fresh) {
                cache[key]?.takeIf { clock() - it.completedAt < maxAgeMs }?.let { return Prepared.Ready(it.result) }
            }
            // An identical in-flight read is this instant's data either way, so a fresh caller joins it too; only completed results respect freshness.
            val existing = inFlight[key]
            owner = existing == null
            deferred = existing ?: CompletableDeferred<ReadResult<WatchPage>>()
                .also { inFlight[key] = it }
        }
        if (!owner) return Prepared.Joined(deferred)
        val result = try {
            load(videoId, context, http)
        } catch (error: Throwable) {
            synchronized(lock) {
                if (inFlight[key] === deferred) inFlight.remove(key)
                deferred.completeExceptionally(error)
            }
            throw error
        }
        if (!result.ok) {
            // Failures aren't shareable state: joiners either retry as new owners or surface the same failure.
            val error = result.error ?: RequestError(
                RequestFailure.PARSE, "missing_response")
            val failure: Throwable = if (error.kind == RequestFailure.CANCELLED) {
                CancellationException(error.code)
            } else {
                MediaException(error)
            }
            synchronized(lock) {
                if (inFlight[key] === deferred) inFlight.remove(key)
                deferred.completeExceptionally(failure)
            }
            throw failure
        }
        synchronized(lock) {
            if (inFlight[key] === deferred) {
                inFlight.remove(key)
                cache[key] = Cached(result, clock())
                while (cache.size > maxEntries) cache.remove(cache.keys.first())
            }
            deferred.complete(result)
        }
        return Prepared.Ready(result)
    }

    private fun detailsKey(videoId: String, context: RequestContext): DetailsKey {
        val credentials = context.webSession?.takeIf { it.signedIn }?.cookies ?: context.visitorCookie
        val digest = credentials?.let {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8))
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }
        }
        return DetailsKey(context.ledgerScope(), videoId, context.language, context.region, context.generation, digest)
    }

    /** Announces an actual playback resolve, never speculative work that has not started. */
    internal fun beginPlayerDetails(videoId: String, context: RequestContext): DetailsProducer? = synchronized(lock) {
        val key = detailsKey(videoId, context)
        detailsFlights[key]?.let { return@synchronized DetailsProducer(it, owner = false) }
        if (detailsFlights.size >= 16) return@synchronized null
        val flight = DetailsFlight(key, detailsEpoch)
        detailsFlights[key] = flight
        DetailsProducer(flight, owner = true)
    }

    /** Only public metadata crosses playback profiles; account/visitor tracking keeps its own issuer. */
    internal fun completePlayerDetails(producer: DetailsProducer?, details: PlayerDetails?) = synchronized(lock) {
        val flight = producer?.flight ?: return@synchronized
        if (flight.epoch != detailsEpoch || detailsFlights[flight.key] !== flight) return@synchronized
        val public = details?.takeIf { it.videoId == flight.key.videoId }?.copy(tracking = null)
        if (public != null) cacheDetails(flight.key, public)
        detailsFlights.remove(flight.key)
        flight.response.complete(public)
    }

    /** A failed joiner cannot abandon the still-running owner; a failed owner releases Watch immediately. */
    internal fun abandonPlayerDetails(producer: DetailsProducer?) {
        if (producer?.owner == true) completePlayerDetails(producer, null)
    }

    internal fun preparePlayerDetails(videoId: String, context: RequestContext, fresh: Boolean): PreparedDetails? = synchronized(lock) {
        val key = detailsKey(videoId, context)
        if (!fresh) detailsCache[key]?.takeIf { clock() - it.publishedAt < PLAYER_DETAILS_MAX_AGE_MS }
            ?.let { return@synchronized PreparedDetails.Ready(it.details) }
        detailsFlights[key]?.let { PreparedDetails.Waiting(it.response) }
    }

    private fun cacheDetails(key: DetailsKey, details: PlayerDetails) {
        detailsCache[key] = CachedDetails(details, clock())
        while (detailsCache.size > 16) detailsCache.remove(detailsCache.keys.first())
    }

    /** Publishes completed public metadata; viewer state and tracking are independently loaded. */
    fun publishPlayerDetails(videoId: String, context: RequestContext, details: PlayerDetails) {
        if (videoId.isBlank() || details.videoId != videoId) return
        val key = detailsKey(videoId, context)
        synchronized(lock) {
            cacheDetails(key, details.copy(tracking = null))
        }
    }

    /** Returns fresh [PlayerDetails] published by playback extraction for this session and locale. */
    fun playerDetails(videoId: String, context: RequestContext): PlayerDetails? {
        val key = detailsKey(videoId, context)
        return synchronized(lock) {
            detailsCache[key]?.takeIf { clock() - it.publishedAt < PLAYER_DETAILS_MAX_AGE_MS }?.details
        }
    }

    /** Evicts cached /next responses for a single video while preserving unrelated videos and player details. */
    fun evictVideo(videoId: String) = synchronized(lock) {
        cache.keys.removeAll { it.videoId == videoId }
    }

    /** Evicts all cached /next pages (e.g. after channel subscription toggle) without dropping player details. */
    fun evictWatchPages() = synchronized(lock) {
        cache.clear()
    }

    fun clear() = synchronized(lock) {
        cache.clear()
        inFlight.clear()
        detailsCache.clear()
        detailsEpoch++
        detailsFlights.values.forEach { it.response.complete(null) }
        detailsFlights.clear()
    }

    private companion object {
        const val PLAYER_DETAILS_MAX_AGE_MS = 30_000L
    }
}
