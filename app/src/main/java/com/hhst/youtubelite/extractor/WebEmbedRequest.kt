package com.hhst.youtubelite.extractor

import org.json.JSONObject

/**
 * The embed page binds [visitor] and [encryptedHostFlags] together. A WEB_EMBEDDED_PLAYER
 * /player request must carry that visitor in X-Goog-Visitor-Id plus the same page's
 * encryptedHostFlags (and a third-party embed context), otherwise YouTube answers
 * "This video is unavailable".
 */
internal data class WebEmbedConfig(
    val visitor: String,
    val encryptedHostFlags: String,
    val scriptUrl: String? = null,
)

private val VISITOR_PATTERN = Regex("\"(?:VISITOR_DATA|visitorData)\"\\s*:\\s*\"([^\"]+)\"")
private val HOST_FLAGS_PATTERN = Regex("\"encryptedHostFlags\"\\s*:\\s*\"([^\"]+)\"")
private val SCRIPT_URL_PATTERN = Regex("\"jsUrl\"\\s*:\\s*\"(/s/player/[^\"]+)\"")
private val PLAYER_PATH_PATTERN = Regex("/s/player/([A-Za-z0-9_-]+)/")

internal fun parseWebEmbedConfig(html: String): WebEmbedConfig? {
    val anchor = html.indexOf("WEB_PLAYER_CONTEXT_CONFIG_ID_EMBEDDED_PLAYER")
    if (anchor < 0) return null
    val visitorMatch = VISITOR_PATTERN.find(html) ?: return null
    val visitor = visitorMatch.groupValues[1].takeIf { it.isNotBlank() && it.length <= 8192 } ?: return null
    val flagsMatch = HOST_FLAGS_PATTERN.find(html.substring(anchor)) ?: return null
    val flags = flagsMatch.groupValues[1].takeIf { it.isNotBlank() } ?: return null
    val scriptPath = SCRIPT_URL_PATTERN.find(html.substring(anchor))?.groupValues?.get(1)
    return WebEmbedConfig(visitor, flags, scriptPath?.let { "https://www.youtube.com$it" })
}

internal fun webEmbedTvScript(embedScriptUrl: String?): String? =
    embedScriptUrl?.let { PLAYER_PATH_PATTERN.find(it)?.groupValues?.get(1) }?.let { player ->
        "https://www.youtube.com/s/player/$player/tv-player-es6.vflset/tv-player-es6.js"
    }

internal fun webEmbedScriptCandidates(embedScriptUrl: String?, fallback: String?): List<String> {
    val candidates = LinkedHashSet<String>()
    // The embed page's own base.js has no extractable n solver; the full TV player
    // of the same player version carries the n function used by web_embedded responses.
    webEmbedTvScript(embedScriptUrl)?.let { candidates += it }
    fallback?.takeIf { it.startsWith("https://www.youtube.com/s/player/") }?.let { candidates += it }
    return candidates.toList()
}

internal data class PlaybackChallenges(val signatures: Set<String>, val throttles: Set<String>)

/**
 * Extracts the signature and n-throttle values MSC will ask the solver for after it parses a
 * player response. The WEB_EMBEDDED_PLAYER response uses a different player script than the
 * session script, so its n values are solved ahead of time with the embed script.
 */
internal fun playbackChallenges(body: String): PlaybackChallenges {
    val signatures = LinkedHashSet<String>()
    val throttles = LinkedHashSet<String>()
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return PlaybackChallenges(emptySet(), emptySet())
    val streaming = root.optJSONObject("streamingData") ?: return PlaybackChallenges(emptySet(), emptySet())
    fun addUrl(url: String?) {
        if (url.isNullOrBlank()) return
        queryParam(url, "n")?.let(throttles::add)
    }
    fun addCipher(cipher: String?) {
        if (cipher.isNullOrBlank()) return
        val map = parseQuery(cipher)
        map["s"]?.let(signatures::add)
        addUrl(map["url"])
    }
    for (key in listOf("formats", "adaptiveFormats")) {
        val array = streaming.optJSONArray(key) ?: continue
        for (i in 0 until array.length()) {
            val format = array.optJSONObject(i) ?: continue
            addUrl(format.optString("url").takeIf { it.isNotBlank() })
            val cipher = format.optString("signatureCipher").takeIf { it.isNotBlank() }
                ?: format.optString("cipher").takeIf { it.isNotBlank() }
            addCipher(cipher)
        }
    }
    return PlaybackChallenges(signatures, throttles)
}

/**
 * YouTube attaches liveStreamability to premieres/ended streams too; MSC then treats
 * the VOD as live and selects only the throttled HLS manifest. A response with direct
 * formats and without videoDetails.isLive is a VOD.
 */
internal fun normalizeEmbeddedResponse(body: String): String {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return body
    val streaming = root.optJSONObject("streamingData") ?: return body
    val playability = root.optJSONObject("playabilityStatus") ?: return body
    if (!playability.has("liveStreamability") || root.optJSONObject("videoDetails")?.optBoolean("isLive") == true) return body
    val formats = streaming.optJSONArray("formats")
    val hasDirectUrl = formats != null && (0 until formats.length()).any { i ->
        formats.optJSONObject(i)?.optString("url")?.isNotBlank() == true
    }
    if (!hasDirectUrl) return body
    playability.remove("liveStreamability")
    streaming.remove("hlsManifestUrl")
    return root.toString()
}

private fun parseQuery(text: String): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    for (part in text.split('&')) {
        if (part.isEmpty()) continue
        val eq = part.indexOf('=')
        val rawKey = if (eq < 0) part else part.substring(0, eq)
        val rawValue = if (eq < 0) "" else part.substring(eq + 1)
        val key = runCatching { java.net.URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey)
        val value = runCatching { java.net.URLDecoder.decode(rawValue, "UTF-8") }.getOrDefault(rawValue)
        map[key] = value
    }
    return map
}

private fun queryParam(url: String, name: String): String? {
    val end = url.indexOf('#').takeIf { it >= 0 } ?: url.length
    val main = url.substring(0, end)
    val mark = main.indexOf('?')
    if (mark < 0) return null
    return parseQuery(main.substring(mark + 1))[name]?.takeIf { it.isNotEmpty() }
}

internal fun isWebEmbedPlayerRequest(url: String, body: String): Boolean =
    url.startsWith("https://www.youtube.com/youtubei/v1/player") &&
        body.contains("\"clientName\":\"WEB_EMBEDDED_PLAYER\"")

internal fun webEmbedVideoId(body: String): String? =
    runCatching { JSONObject(body).optString("videoId").takeIf { it.isNotBlank() } }.getOrNull()

internal fun webEmbedLocale(body: String): Pair<String, String> {
    val client = runCatching { JSONObject(body).optJSONObject("context")?.optJSONObject("client") }.getOrNull()
    val hl = client?.optString("hl")?.takeIf { it.matches(Regex("[A-Za-z-]{2,8}")) } ?: "en"
    val gl = client?.optString("gl")?.takeIf { it.matches(Regex("[A-Za-z]{2}")) } ?: "US"
    return hl to gl
}

internal fun patchWebEmbedRequest(
    headers: Map<String, String>,
    body: String,
    config: WebEmbedConfig,
    userAgent: String,
    signatureTimestamp: Int? = null,
): Pair<Map<String, String>, String>? {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
    val context = root.optJSONObject("context") ?: return null
    val client = context.optJSONObject("client") ?: return null
    context.put("thirdParty", JSONObject().put("embedUrl", "https://www.reddit.com/"))
    context.put("user", JSONObject().put("enableSafetyMode", false).put("lockedSafetyMode", false))
    client.put("clientScreen", "WATCH")
    client.put("userAgent", userAgent)
    client.put("browserName", "Safari")
    client.put("browserVersion", "605.1.15")
    client.put("acceptLanguage", client.optString("hl").ifBlank { "en" })
    client.put("acceptRegion", client.optString("gl").ifBlank { "US" })
    client.put("utcOffsetMinutes", 0)
    val playback = root.optJSONObject("playbackContext")
        ?: JSONObject().also { root.put("playbackContext", it) }
    val content = playback.optJSONObject("contentPlaybackContext")
        ?: JSONObject().also { playback.put("contentPlaybackContext", it) }
    content.put("html5Preference", "HTML5_PREF_WANTS")
    content.put("lactMilliseconds", 60000)
    content.put("isInlinePlaybackNoAd", true)
    content.put("encryptedHostFlags", config.encryptedHostFlags)
    // WEB_EMBEDDED_PLAYER media URLs are bound to the signatureTimestamp of the script
    // whose n-function solves the response. The watch page's desktop player script has
    // a different timestamp, and URLs issued for it are rejected with HTTP 403.
    if (signatureTimestamp != null && signatureTimestamp > 0) {
        content.put("signatureTimestamp", signatureTimestamp)
    }
    playback.put("devicePlaybackCapabilities",
        JSONObject().put("supportsVp9Encoding", true).put("supportXhr", true))
    val patchedHeaders = headers.toMutableMap()
    val visitorKey = patchedHeaders.keys.firstOrNull { it.equals("X-Goog-Visitor-Id", true) }
    if (visitorKey != null) patchedHeaders[visitorKey] = config.visitor
    else patchedHeaders["X-Goog-Visitor-Id"] = config.visitor
    val agentKey = patchedHeaders.keys.firstOrNull { it.equals("User-Agent", true) }
    if (agentKey != null) patchedHeaders[agentKey] = userAgent else patchedHeaders["User-Agent"] = userAgent
    return patchedHeaders to root.toString()
}
