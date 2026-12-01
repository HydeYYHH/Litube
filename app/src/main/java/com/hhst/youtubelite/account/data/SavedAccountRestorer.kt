package com.hhst.youtubelite.account.data

import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.MediaSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import okhttp3.OkHttpClient

/** Startup and account-page retries share one installation, independent of a waiting activity. */
internal class SavedAccountRestorer(
    http: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    // Installation changes the canonical generation; this transport owns only its cancellation lifetime.
    private val client = MediaClient(http, http)
    private var active: Deferred<RequestContext>? = null

    @Synchronized fun restore(retry: Boolean = false): Deferred<RequestContext> {
        active?.takeIf { it.isActive }?.let { return it }
        return scope.async {
            client.read { _, transport -> MediaSession.restore(transport, retry) }
        }.also { active = it }
    }
}
