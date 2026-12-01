package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.home.domain.FeedMenuEndpoint
import java.util.Base64

/**
 * TV's shared recommendation context menu (field 175, observed from signed-in Home get_panel). The recommendation source is required or the menu drops to save/share only; menu READ only — never a synthesized feedback token; recommendation feeds only (search, subscriptions, history and user collections keep their own capabilities).
 */
internal fun recommendationMenuEndpoint(videoId: String): FeedMenuEndpoint? {
    if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
    val browseId = "FEwhat_to_watch".toByteArray(Charsets.UTF_8)
    val source = byteArrayOf(8, 2, 18, browseId.size.toByte()) + browseId
    val menu = byteArrayOf(10, 11) + videoId.toByteArray(Charsets.UTF_8) +
        byteArrayOf(32, 158.toByte(), 1, 66, source.size.toByte()) + source
    val params = byteArrayOf(250.toByte(), 10, menu.size.toByte()) + menu
    return FeedMenuEndpoint("PAcontext_menu", Base64.getUrlEncoder().encodeToString(params))
}
