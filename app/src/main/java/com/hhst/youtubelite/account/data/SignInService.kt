package com.hhst.youtubelite.account.data

import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.MediaSession
import com.liskovsoft.youtubeapi.videoinfo.V2.Account
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import okhttp3.OkHttpClient

interface SignInService {
    suspend fun complete(session: WebSession): List<Account>
}

/** Account installation succeeds only after MSC validates the browser identity. */
class MediaSignInService(http: OkHttpClient) : SignInService {
    private val client = MediaClient(http)
    override suspend fun complete(session: WebSession): List<Account> = client.read { _, transport ->
        MediaSession.completeSignIn(session, transport)
    }
}
