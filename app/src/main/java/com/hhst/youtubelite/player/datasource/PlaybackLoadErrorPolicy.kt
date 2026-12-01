@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player.datasource

import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.net.SocketTimeoutException

/** Let source recovery own invalid URLs and initialization requests that never made progress. */
internal class PlaybackLoadErrorPolicy(private val nanoTime: () -> Long = System::nanoTime) : DefaultLoadErrorHandlingPolicy() {
    /** One quick probe before trusting an ad-derived availability estimate. */
    private companion object {
        const val PROBE_RETRY_MS = 600L
    }

    override fun getFallbackSelectionFor(
        options: LoadErrorHandlingPolicy.FallbackOptions,
        info: LoadErrorHandlingPolicy.LoadErrorInfo,
    ): LoadErrorHandlingPolicy.FallbackSelection? = if (info.isInitOpenTimeout()) null else when (PlaybackRecovery.classify(info.exception)) {
        PlaybackRecovery.Reason.HTTP_403, PlaybackRecovery.Reason.INVALID_MEDIA_RESPONSE, PlaybackRecovery.Reason.MANIFEST_UNAVAILABLE,
        PlaybackRecovery.Reason.URL_STALE, PlaybackRecovery.Reason.SESSION_CHANGED -> null
        else -> super.getFallbackSelectionFor(options, info)
    }

    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        // Initialization timeouts go straight to finite source recovery; mid-stream chunk open timeouts
        // get one normal retry while buffered media keeps playing.
        if (info.isInitOpenTimeout()) return C.TIME_UNSET
        if (info.isOpenTimeout() && info.errorCount > 1) return C.TIME_UNSET
        val readiness = generateSequence<Throwable>(info.exception) { it.cause }
            .take(16).filterIsInstance<MediaNotReadyException>().firstOrNull()
        readiness?.let {
            val remaining = it.retryAtNanos - nanoTime()
            if (remaining > 0) {
                // The dry horizon comes from a pre-roll ad estimate, not a real content gate: the refusal is usually transient. Probe once quickly, then accept the estimate.
                if (info.errorCount <= 1) return PROBE_RETRY_MS
                return ((remaining + 999_999) / 1_000_000).coerceAtMost(30_000)
            }
        }
        return when (PlaybackRecovery.classify(info.exception)) {
            PlaybackRecovery.Reason.HTTP_403, PlaybackRecovery.Reason.INVALID_MEDIA_RESPONSE, PlaybackRecovery.Reason.MANIFEST_UNAVAILABLE, PlaybackRecovery.Reason.URL_STALE,
            PlaybackRecovery.Reason.SESSION_CHANGED -> C.TIME_UNSET
            PlaybackRecovery.Reason.TRANSPORT_FAILED ->
                if (info.mediaLoadData.dataType == C.DATA_TYPE_MEDIA_INITIALIZATION &&
                    info.loadEventInfo.bytesLoaded == 0L) C.TIME_UNSET
                else super.getRetryDelayMsFor(info)
            null -> super.getRetryDelayMsFor(info)
        }
    }

    private fun LoadErrorHandlingPolicy.LoadErrorInfo.isInitOpenTimeout(): Boolean =
        mediaLoadData.dataType == C.DATA_TYPE_MEDIA_INITIALIZATION && isOpenTimeout()

    private fun LoadErrorHandlingPolicy.LoadErrorInfo.isOpenTimeout(): Boolean =
        loadEventInfo.bytesLoaded == 0L && generateSequence<Throwable>(exception) { it.cause }
            .take(16).any { it is SocketTimeoutException && it.message == "MEDIA_OPEN_TIMEOUT" }
}
