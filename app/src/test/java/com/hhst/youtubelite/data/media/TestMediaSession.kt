package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession

/** Installs a server-validated fixture identity through the production cookie flow. */
internal fun signInTestAccount(accountId: String = "owner", accountIndex: Int = 0): RequestContext {
    val escaped = accountId.replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\r", "\\r").replace("\n", "\\n")
    val profiles = """{"accountItem":{"accountId":"$escaped","accountName":{"simpleText":"Test account"},"isSelected":true}}"""
    MediaSession.completeSignIn(WebSession("SAPISID=test-fixture", accountIndex), object : HttpClient {
        override fun execute(request: HttpRequest) = HttpReply(200, profiles)
    })
    return MediaSession.snapshot()
}
