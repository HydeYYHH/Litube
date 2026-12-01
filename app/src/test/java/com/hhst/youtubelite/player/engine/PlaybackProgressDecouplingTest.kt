package com.hhst.youtubelite.player.engine

import com.hhst.youtubelite.player.sponsor.SponsorBlockManager
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackProgressDecouplingTest {

    @Test fun adaptiveTickerRelaxesToOneSecondWhenControlsHiddenAndNoNearbyEvents() {
        val segments = listOf(SponsorBlockManager.Segment(startMs = 60_000L, endMs = 75_000L, category = "sponsor"))

        // Controls visible -> 250 ms.
        assertEquals(
            PlaybackEngine.TICK_FAST_MS,
            computeProgressTickMs(highFrequencyUi = true, positionMs = 10_000L, durationMs = 180_000L, segments = segments, isLive = false),
        )
        // Controls hidden, far from sponsor segment and video end -> 1,000 ms.
        assertEquals(
            PlaybackEngine.TICK_IDLE_MS,
            computeProgressTickMs(highFrequencyUi = false, positionMs = 10_000L, durationMs = 180_000L, segments = segments, isLive = false),
        )
        // Controls hidden, approaching SponsorBlock segment within 5 s -> 250 ms.
        assertEquals(
            PlaybackEngine.TICK_FAST_MS,
            computeProgressTickMs(highFrequencyUi = false, positionMs = 56_000L, durationMs = 180_000L, segments = segments, isLive = false),
        )
        // Controls hidden, inside SponsorBlock segment -> 250 ms.
        assertEquals(
            PlaybackEngine.TICK_FAST_MS,
            computeProgressTickMs(highFrequencyUi = false, positionMs = 65_000L, durationMs = 180_000L, segments = segments, isLive = false),
        )
        // Controls hidden, past SponsorBlock segment -> back to 1,000 ms.
        assertEquals(
            PlaybackEngine.TICK_IDLE_MS,
            computeProgressTickMs(highFrequencyUi = false, positionMs = 80_000L, durationMs = 180_000L, segments = segments, isLive = false),
        )
        // Controls hidden, within 20 s tail of VOD -> 250 ms for accurate prewarm/end.
        assertEquals(
            PlaybackEngine.TICK_FAST_MS,
            computeProgressTickMs(highFrequencyUi = false, positionMs = 165_000L, durationMs = 180_000L, segments = emptyList(), isLive = false),
        )
        // Live stream with controls hidden stays at 1,000 ms.
        assertEquals(
            PlaybackEngine.TICK_IDLE_MS,
            computeProgressTickMs(highFrequencyUi = false, positionMs = 165_000L, durationMs = 180_000L, segments = emptyList(), isLive = true),
        )
    }
}
