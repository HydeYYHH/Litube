package com.hhst.youtubelite.player.engine

import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection

/**
 * Policy-split LoadControl:
 * - Data Saver OFF: smoothness-first (full 25-50s delegate buffer, 15s paused cushion, no early ramp cliff,
 *   conservative startup and adaptive rebuffer recovery 2.5s -> 3.5s).
 * - Data Saver ON: traffic-first (6-12s hysteresis window, 500ms paused cap, no background preloading).
 */
@UnstableApi
internal class DataSavingLoadControl(
    private val enabled: () -> Boolean,
    private val delegate: LoadControl = defaultLoadControl(),
) : LoadControl {
    @Volatile private var rebufferCount: Int = 0
    @Volatile private var dataSaverLoading: Boolean = true

    internal fun onNewPlayback() {
        rebufferCount = 0
        dataSaverLoading = true
    }

    internal fun onMidPlaybackRebuffer() {
        rebufferCount = (rebufferCount + 1).coerceAtMost(MAX_REBUFFER_STEP)
    }

    // Java default methods are not forwarded by Kotlin interface delegation.
    override fun onPrepared(playerId: PlayerId) = delegate.onPrepared(playerId)
    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>) = delegate.onTracksSelected(parameters, trackGroups, trackSelections)
    override fun onStopped(playerId: PlayerId) = delegate.onStopped(playerId)
    override fun onReleased(playerId: PlayerId) = delegate.onReleased(playerId)
    override fun getAllocator(playerId: PlayerId) = delegate.getAllocator(playerId)

    override fun getBackBufferDurationUs(playerId: PlayerId): Long =
        if (enabled()) DATA_SAVER_BACK_BUFFER_US else delegate.getBackBufferDurationUs(playerId)

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean =
        if (enabled()) false else delegate.retainBackBufferFromKeyframe(playerId)

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val rebuffers = rebufferCount
        if (parameters.rebuffering && rebuffers > 0) {
            val steppedUs = (BASE_REBUFFER_US + (rebuffers - 1).toLong() * REBUFFER_STEP_US)
                .coerceAtMost(MAX_REBUFFER_US)
            val requiredUs = Util.getMediaDurationForPlayoutDuration(steppedUs, parameters.playbackSpeed)
            return parameters.bufferedDurationUs >= requiredUs
        }
        return delegate.shouldStartPlayback(parameters)
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val saving = enabled()
        if (!parameters.playWhenReady) {
            val pausedLimitUs = if (saving) PAUSED_BUFFER_DATA_SAVER_US else PAUSED_BUFFER_SMOOTH_US
            if (parameters.bufferedDurationUs >= pausedLimitUs) return false
        }
        if (saving) {
            val speed = parameters.playbackSpeed.coerceAtLeast(1f)
            val lowUs = (DATA_SAVER_MIN_BUFFER_US * speed).toLong()
            val highUs = (DATA_SAVER_MAX_BUFFER_US * speed).toLong()
            val buffered = parameters.bufferedDurationUs
            dataSaverLoading = when {
                buffered < lowUs -> true
                buffered >= highUs -> false
                else -> dataSaverLoading
            }
            if (!dataSaverLoading) return false
        } else {
            dataSaverLoading = true
        }
        return delegate.shouldContinueLoading(parameters)
    }

    override fun shouldContinuePreloading(
        playerId: PlayerId,
        timeline: Timeline,
        mediaPeriodId: MediaPeriodId,
        bufferedDurationUs: Long,
    ): Boolean = !enabled() &&
        delegate.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)

    companion object {
        internal const val BASE_REBUFFER_US = 2_500_000L
        internal const val REBUFFER_STEP_US = 500_000L
        internal const val MAX_REBUFFER_US = 3_500_000L
        internal const val MAX_REBUFFER_STEP = 3
        internal const val PAUSED_BUFFER_SMOOTH_US = 15_000_000L
        internal const val PAUSED_BUFFER_DATA_SAVER_US = 500_000L
        internal const val DATA_SAVER_MIN_BUFFER_US = 6_000_000L
        internal const val DATA_SAVER_MAX_BUFFER_US = 12_000_000L
        internal const val DATA_SAVER_BACK_BUFFER_US = 4_000_000L
    }
}
