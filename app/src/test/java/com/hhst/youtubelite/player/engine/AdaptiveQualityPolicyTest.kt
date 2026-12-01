package com.hhst.youtubelite.player.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveQualityPolicyTest {
    @Test fun capsAutoResolutionByDisplayViewportMeteredNetworkAndDataSaver() {
        // Wi-Fi fullscreen caps to device display tier (default 1080p; 1440p/2160p on higher-res screens).
        assertEquals(1080, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = false, viewport = PlaybackViewport.FULLSCREEN))
        assertEquals(1440, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = false, viewport = PlaybackViewport.FULLSCREEN, displayMaxHeight = 1440))
        assertEquals(2160, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = false, viewport = PlaybackViewport.FULLSCREEN, displayMaxHeight = 2160))
        // Shorts caps at 1080p on Wi-Fi even on 1440p/4K screens, 720p on default cellular.
        assertEquals(1080, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = false, viewport = PlaybackViewport.SHORTS, displayMaxHeight = 2160))
        assertEquals(720, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = true, dataSaver = false, viewport = PlaybackViewport.SHORTS, displayMaxHeight = 1440))
        // Wi-Fi portrait unlocks 1080p bounded by display tier when Data Saver is off; metered cellular caps to 720p.
        assertEquals(1080, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = false, viewport = PlaybackViewport.PORTRAIT))
        assertEquals(720, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = true, dataSaver = false, viewport = PlaybackViewport.PORTRAIT))
        assertEquals(480, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = false, viewport = PlaybackViewport.PIP))
        assertEquals(360, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = false, viewport = PlaybackViewport.MINI))
        // Metered cellular fullscreen defaults to 720p, honors custom 480p or 0 (bounded by display cap).
        assertEquals(720, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = true, dataSaver = false, viewport = PlaybackViewport.FULLSCREEN))
        assertEquals(480, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = true, dataSaver = false, viewport = PlaybackViewport.FULLSCREEN, cellularCapHeight = 480))
        assertEquals(1080, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = true, dataSaver = false, viewport = PlaybackViewport.FULLSCREEN, cellularCapHeight = 0))
        // Data saver caps to 480p fullscreen/portrait/shorts and 360p PiP/mini.
        assertEquals(480, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = true, viewport = PlaybackViewport.FULLSCREEN))
        assertEquals(480, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = true, viewport = PlaybackViewport.SHORTS))
        assertEquals(360, AdaptiveQualityPolicy.maxAutoVideoHeight(
            metered = false, dataSaver = true, viewport = PlaybackViewport.PIP))
        assertEquals(720, AdaptiveQualityPolicy.displayHeightCap(720))
        assertEquals(1080, AdaptiveQualityPolicy.displayHeightCap(1080))
        assertEquals(1440, AdaptiveQualityPolicy.displayHeightCap(1440))
        assertEquals(2160, AdaptiveQualityPolicy.displayHeightCap(2160))
    }
}
