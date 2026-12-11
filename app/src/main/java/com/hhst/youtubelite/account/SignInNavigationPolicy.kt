package com.hhst.youtubelite.account

import java.net.URI
import java.util.Locale

/**
 * Navigation rules for the dedicated sign-in WebView.
 *
 * Google sign-in can pass through regional account hosts, interstitials such as
 * gds.google.com, consent.youtube.com and an institution's Workspace SSO provider.
 * Keeping the whole flow in the WebView is therefore more important than pinning
 * every redirect to a short host allowlist. Only main-frame HTTPS navigations are
 * admitted; credentials in the URL, nonstandard ports and external schemes stay blocked.
 */
internal object SignInNavigationPolicy {
    fun isAllowedMainFrame(url: String?): Boolean {
        val uri = parse(url) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.port in setOf(-1, 443) &&
            uri.userInfo == null
    }

    fun isYouTubePage(url: String?): Boolean {
        val uri = parse(url) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            (host == "youtube.com" || host.endsWith(".youtube.com"))
    }

    private fun parse(url: String?): URI? =
        if (url.isNullOrBlank()) null else runCatching { URI(url) }.getOrNull()
}
