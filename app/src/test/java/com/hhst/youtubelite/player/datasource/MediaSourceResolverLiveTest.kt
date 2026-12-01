package com.hhst.youtubelite.player.datasource

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSourceResolverLiveTest {

    @Test fun liveConfigurationTargetsLowLatencyWithSmoothCatchUpBounds() {
        val config = MediaSourceResolver.buildLiveConfiguration()
        assertEquals(5_000L, config.targetOffsetMs)
        assertEquals(3_000L, config.minOffsetMs)
        assertEquals(12_000L, config.maxOffsetMs)
        assertEquals(0.97f, config.minPlaybackSpeed, 0.0001f)
        assertEquals(1.05f, config.maxPlaybackSpeed, 0.0001f)
        assertTrue(config.minOffsetMs < config.targetOffsetMs && config.targetOffsetMs < config.maxOffsetMs)
        assertTrue(config.minPlaybackSpeed < 1.0f && config.maxPlaybackSpeed > 1.0f)
    }
}
