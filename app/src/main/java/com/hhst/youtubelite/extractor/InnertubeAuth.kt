package com.hhst.youtubelite.extractor

import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession

/** Playback challenge headers use the same WEB credentials as MSC requests. */
object InnertubeAuth {
    fun headers(
        session: YoutubeWebSession,
        client: StreamClient,
        origin: String,
        timestampSeconds: Long,
    ): Map<String, List<String>> {
        val headers = LinkedHashMap<String, List<String>>()
        headers["User-Agent"] = listOf(client.userAgent(session))
        headers["Origin"] = listOf(origin)
        headers["Referer"] = listOf("$origin/")
        headers["Content-Type"] = listOf("application/json")
        headers["X-Youtube-Client-Name"] = listOf(client.clientId.toString())
        headers["X-Youtube-Client-Version"] = listOf(client.version(session))
        if (!session.visitorData.isNullOrEmpty()) {
            headers["X-Goog-Visitor-Id"] = listOf(session.visitorData)
        }
        if (!client.supportsCookies || origin != "https://www.youtube.com") return headers
        val cookie = session.cookies(origin)
        if (cookie.isEmpty()) return headers
        headers["Cookie"] = listOf(cookie)
        if (session.account == WebAccount.ANONYMOUS) return headers
        headers["X-Youtube-Bootstrap-Logged-In"] = listOf("true")
        val web = session.requestContext?.webSession ?: WebSession(cookie, session.accountIndex)
        web.headers(timestampSeconds).forEach { (name, value) -> headers[name] = listOf(value) }
        session.delegatedId?.let { headers["X-Goog-PageId"] = listOf(it) }
        return headers
    }

}
