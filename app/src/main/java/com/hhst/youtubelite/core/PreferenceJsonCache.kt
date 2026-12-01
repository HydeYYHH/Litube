package com.hhst.youtubelite.core

import com.hhst.youtubelite.diagnostics.AppLog
import org.json.JSONObject

class PreferenceJsonCache(
    private val kv: PreferenceStore,
) : JsonCache {

    override fun <T : Any> get(key: String, type: Class<T>): T? {
        return getWithExpiry(key, type)?.first
    }

    override fun <T : Any> getWithExpiry(key: String, type: Class<T>): Pair<T, Long?>? {
        val raw = kv.readString(key) ?: return null
        if (raw.isEmpty()) return null
        return try {
            val entry = JSONObject(raw)
            val until = entry.getLong("until")
            if (until <= System.currentTimeMillis()) {
                // Expired entries must actually go — progress keys would otherwise
                // accumulate one dead entry per watched video.
                AppLog.detail(AppLog.Category.STORAGE, "cache_expired", mapOf("namespace" to key.substringBefore(':').take(32)))
                kv.remove(key)
                return null
            }
            val decoded: T = if (type == String::class.java) {
                @Suppress("UNCHECKED_CAST")
                entry.getString("str") as T
            } else {
                JsonCacheCodec.decodeObject(entry.getJSONObject("obj").toString(), type)
            }
            decoded to until
        } catch (e: Exception) {
            kv.remove(key)
            AppLog.event(AppLog.Category.STORAGE, "cache_corrupt", mapOf("namespace" to key.substringBefore(':').take(32), "value_type" to type.simpleName), e)
            null
        }
    }

    override fun put(key: String, value: Any, ttlMs: Long) {
        val entry = JSONObject()
        entry.put("until", System.currentTimeMillis() + ttlMs)
        try {
            if (value is String) entry.put("str", value)
            else entry.put("obj", JSONObject(JsonCacheCodec.encodeObject(value)))
            kv.putString(key, entry.toString())
        } catch (e: Exception) {
            AppLog.event(AppLog.Category.STORAGE, "cache_write_failed",
                mapOf("namespace" to key.substringBefore(':').take(32), "value_type" to value.javaClass.simpleName), e, critical = true)
        }
    }

    override fun invalidate(key: String) {
        kv.remove(key)
    }
}
