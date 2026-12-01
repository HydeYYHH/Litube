package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.loadWatch
import com.liskovsoft.youtubeapi.videoinfo.V2.loadWatchResume

/** Reads fresh account progress, reusing an in-flight/just-completed Watch read or projecting /next to resume fields only. */
class MediaResumePosition(private val client: MediaClient,
    private val shared: SharedWatchReads? = null) {
    suspend fun load(videoId: String): Long? {
        if (ContentSource.fixtures || MediaSession.privateBrowsing()) return null
        val outcome = client.read { context, http ->
            if (!context.signedIn || MediaSession.privateBrowsing()) return@read null
            val sharedRead = shared?.joinOrRecent(videoId, context)
            if (sharedRead != null) Outcome.Shared(sharedRead, context)
            else Outcome.Direct(loadWatchResume(videoId, context, http = http).requireValue())
        } ?: return null
        val resumeSeconds = when (outcome) {
            is Outcome.Direct -> outcome.seconds
            is Outcome.Shared -> {
                val result = shared!!.await(
                    outcome.prepared,
                    retry = {
                        client.requestInSession(outcome.context) { ctx, http ->
                            shared.joinOrRecent(videoId, ctx)
                                ?: SharedWatchReads.Prepared.Ready(
                                    loadWatch(videoId, ctx, http = http))
                        }
                    },
                    validate = { client.publishInSession(outcome.context) { Unit } },
                )
                result.requireValue().resumeSeconds
            }
        }
        val position = resumeSeconds
            ?.takeIf { it >= 0 && it <= Long.MAX_VALUE / 1_000 }
            ?.times(1_000)
        return position.takeUnless { MediaSession.privateBrowsing() }
    }

    private sealed interface Outcome {
        data class Direct(val seconds: Long?) : Outcome
        data class Shared(val prepared: SharedWatchReads.Prepared,
            val context: RequestContext) : Outcome
    }
}
