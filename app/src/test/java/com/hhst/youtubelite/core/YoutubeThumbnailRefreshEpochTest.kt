package com.hhst.youtubelite.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeThumbnailRefreshEpochTest {

    @Test fun refreshEpochAdvancesOnResumeAndCacheClear() {
        val initialVersion = YoutubeThumbnail.version.value
        val initialEpoch = YoutubeThumbnail.refreshEpoch.value

        YoutubeThumbnail.onAppResumed()
        assertEquals(initialVersion, YoutubeThumbnail.version.value)
        assertEquals(initialEpoch + 1L, YoutubeThumbnail.refreshEpoch.value)

        YoutubeThumbnail.clearMemory()
        assertEquals(initialVersion + 1L, YoutubeThumbnail.version.value)
        assertTrue(YoutubeThumbnail.refreshEpoch.value >= initialEpoch + 2L)
    }
}
