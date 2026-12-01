package com.hhst.youtubelite.player.datasource

import com.hhst.youtubelite.extractor.Format
import java.security.MessageDigest
import java.util.Base64

/**
 * Byte-cache identity for googlevideo `/videoplayback`: [of] omits rotating sig/expire so 403
 * refreshes still hit cache ("yt:v4:"); [ofQuery] keys raw query ("yt:v2:"); prefixes never collide.
 */
object YoutubePlaybackCacheKey {
    fun of(format: Format): String {
        val identity = format.resourceIdentity
        return if (identity.isNullOrBlank() || format.formatKey == null) "yt:unproven:" + MessageDigest.getInstance("SHA-256").digest(format.url.toByteArray()).joinToString("") { "%02x".format(it) }
        else "yt:v4:" + Base64.getUrlEncoder().withoutPadding().encodeToString(identity.toByteArray())
    }
    private const val VERSION = 2

    fun ofQuery(query: String): String? {
        if (query.isEmpty()) return null
        val params = LinkedHashMap<String, String>()
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            params[part.substring(0, eq)] = part.substring(eq + 1)
        }
        val id = params["id"]?.takeIf { it.isNotBlank() } ?: return null
        val itag = params["itag"]?.takeIf { it.isNotBlank() } ?: return null
        val xtags = params["xtags"].orEmpty()
        val clen = params["clen"].orEmpty()
        return "yt:v$VERSION:$id:$itag:$xtags:$clen"
    }
}
