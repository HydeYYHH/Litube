package com.hhst.youtubelite.data.media

import java.util.LinkedHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Session-scoped short-TTL cache with Single-Flight dedup; never shared across account generations or private browsing. */
internal class MediaReadCache(
    private val maxEntries: Int = 64,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class CacheKey(val generation: Long, val scope: String, val key: String)
    private data class Entry(val value: Any?, val expiresAtMs: Long)

    private val lock = Any()
    private val entries = LinkedHashMap<CacheKey, Entry>(maxEntries, 0.75f, true)
    private val inFlight = HashMap<CacheKey, CompletableDeferred<Any?>>()

    @Suppress("UNCHECKED_CAST")
    suspend fun <T> getOrLoad(
        generation: Long,
        scope: String,
        key: String,
        ttlMs: Long,
        bypass: Boolean = false,
        loader: suspend () -> T,
    ): T {
        if (bypass || ttlMs <= 0L) return loader()
        val cacheKey = CacheKey(generation, scope, key)
        while (true) {
            currentCoroutineContext().ensureActive()
            var owner = false
            var deferred: CompletableDeferred<Any?>? = null
            synchronized(lock) {
                val now = clock()
                val hit = entries[cacheKey]
                if (hit != null && hit.expiresAtMs > now) {
                    return hit.value as T
                }
                if (hit != null) entries.remove(cacheKey)
                val existing = inFlight[cacheKey]
                if (existing != null) {
                    deferred = existing
                } else {
                    owner = true
                    deferred = CompletableDeferred<Any?>().also { inFlight[cacheKey] = it }
                }
            }
            if (!owner) {
                try {
                    return deferred!!.await() as T
                } catch (_: CancellationException) {
                    // Owner was cancelled: retry so this still-active caller can become the owner.
                    currentCoroutineContext().ensureActive()
                }
            } else {
                try {
                    val loaded = loader()
                    currentCoroutineContext().ensureActive()
                    synchronized(lock) {
                        if (inFlight[cacheKey] === deferred) {
                            inFlight.remove(cacheKey)
                            if (loaded != null) {
                                entries[cacheKey] = Entry(loaded, clock() + ttlMs)
                                while (entries.size > maxEntries) entries.remove(entries.keys.first())
                            }
                        }
                        deferred!!.complete(loaded)
                    }
                    return loaded
                } catch (error: Throwable) {
                    synchronized(lock) {
                        if (inFlight[cacheKey] === deferred) inFlight.remove(cacheKey)
                        deferred!!.completeExceptionally(error)
                    }
                    throw error
                }
            }
        }
    }

    fun invalidateAll() = invalidate { true }

    fun invalidate(matches: (String) -> Boolean) = synchronized(lock) {
        entries.keys.removeAll { matches(it.key) }
        // Existing callers finish; new flights start fresh — identity check blocks older owners.
        inFlight.keys.removeAll { matches(it.key) }
    }
}
