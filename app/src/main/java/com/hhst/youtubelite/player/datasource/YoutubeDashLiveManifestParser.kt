package com.hhst.youtubelite.player.datasource

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Period
import androidx.media3.exoplayer.dash.manifest.ProgramInformation
import androidx.media3.exoplayer.dash.manifest.ServiceDescriptionElement
import androidx.media3.exoplayer.dash.manifest.UtcTimingElement

/**
 * Dynamic MPDs advertise real availabilityStartTime but a live-edge-relative timeline, so Media3's
 * epoch seek window clamps; AST zero keeps the window period-relative (current live DASH behavior).
 */
@UnstableApi
open class YoutubeDashLiveManifestParser : DashManifestParser() {

    override fun buildMediaPresentationDescription(
        availabilityStartTimeMs: Long,
        durationMs: Long,
        minBufferTimeMs: Long,
        dynamic: Boolean,
        minUpdatePeriodMs: Long,
        timeShiftBufferDepthMs: Long,
        suggestedPresentationDelayMs: Long,
        publishTimeMs: Long,
        programInformation: ProgramInformation?,
        utcTiming: UtcTimingElement?,
        serviceDescription: ServiceDescriptionElement?,
        location: Uri?,
        periods: List<Period>,
    ): DashManifest = super.buildMediaPresentationDescription(
        0L, durationMs, minBufferTimeMs, dynamic, minUpdatePeriodMs,
        timeShiftBufferDepthMs, suggestedPresentationDelayMs, publishTimeMs,
        programInformation, utcTiming, serviceDescription, location, periods,
    )
}
