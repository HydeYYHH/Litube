package com.hhst.youtubelite.core

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

class StorageMinifiedAndroidTest {
    @Test fun cacheRecordsSurviveOptimization() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        StorageVerification.verify(context)
    }
}
