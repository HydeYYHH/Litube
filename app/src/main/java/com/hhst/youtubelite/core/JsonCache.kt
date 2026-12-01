package com.hhst.youtubelite.core

/** Miss, expiry, and decode failure return null so callers can refetch. */
interface JsonCache {
    fun <T : Any> get(key: String, type: Class<T>): T?
    fun put(key: String, value: Any, ttlMs: Long)
    fun invalidate(key: String)

    /** One-parse read that also reports the entry's absolute expiry (epoch ms), letting layered caches inherit the remaining lifetime without a second decode; null expiry means the caller assumes a full write TTL. */
    fun <T : Any> getWithExpiry(key: String, type: Class<T>): Pair<T, Long?>? =
        get(key, type)?.let { it to null }
}
