package com.hhst.youtubelite.core

import androidx.test.platform.app.InstrumentationRegistry

/**
 * Pins the window to phone geometry (1170x2532 @ 480 = 390x844 dp) — the shared suite window (1600x1200) would exercise wide/rail layouts instead; restores the previous override.
 */
object PhoneWindow {
    private var size: String? = null
    private var density: String? = null

    fun enter(heightDp: Int = 844) {
        size = DeviceEvidence.shell("wm size").substringAfterLast(":").trim()
        density = DeviceEvidence.shell("wm density").substringAfterLast(":").trim()
        DeviceEvidence.shell("wm size 1170x${heightDp * 3}")
        DeviceEvidence.shell("wm density 480")
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(400)
    }

    fun exit() {
        size?.let { DeviceEvidence.shell("wm size $it") }
        density?.let { DeviceEvidence.shell("wm density $it") }
        size = null
        density = null
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(400)
    }
}
