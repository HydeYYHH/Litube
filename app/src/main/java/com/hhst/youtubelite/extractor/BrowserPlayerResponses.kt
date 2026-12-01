package com.hhst.youtubelite.extractor

import kotlinx.serialization.json.JsonObject

/** One-way capture: never delays, replaces or fabricates browser responses. */
class BrowserPlayerResponses(private val sessions: YoutubeSessionProvider) {
    private data class Entry(val scope: String, val semantics: String, val body: String, val at: Long,
                             val generation: Long, val document: () -> Long)
    private val entries = LinkedHashMap<String, Entry>(8, .75f, true)

    fun get(url: String, method: String, body: String?, session: YoutubeWebSession): String? {
        if (method != "POST" || !url.startsWith("https://www.youtube.com/youtubei/v1/player")) return null
        if (body == null) return null
        val semantics = runCatching { (parseJson(body) as JsonObject).toString() }.getOrNull() ?: return null
        val hint = sessions.captureStamp()
        return synchronized(entries) {
            entries.values.firstOrNull { it.scope == hint && it.semantics == semantics && it.generation == it.document() && System.currentTimeMillis() - it.at < 120_000 && sessions.isCurrent(session) }?.body
        }
    }
}
