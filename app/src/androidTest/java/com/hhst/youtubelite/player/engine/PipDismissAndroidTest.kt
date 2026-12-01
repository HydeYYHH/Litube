@file:OptIn(UnstableApi::class)
package com.hhst.youtubelite.player.engine
import android.graphics.Bitmap.CompressFormat.PNG

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi

import android.app.NotificationManager
import android.app.PictureInPictureParams
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.player.service.PlaybackService
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class PipDismissAndroidTest {
    private fun awaitShellTransitionsIdle() {
        if (Build.VERSION.SDK_INT < 35) return
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var transitions = ""
        do {
            transitions = DeviceEvidence.shell(
                "dumpsys activity service com.android.systemui/.SystemUIService WMShell",
            ).substringAfter("ShellTransitions\n", "").substringBefore("SurfaceControlRegistry")
            val active = Regex("(?m)^\\s+active=(.+)$").findAll(transitions)
                .map { it.groupValues[1].trim() }.toList()
            val queuesEmpty = Regex("Pending Transitions:\\s*none\\s*Ready-during-sync Transitions:\\s*none")
                .containsMatchIn(transitions)
            if (queuesEmpty && active.isNotEmpty() && active.all { it == "null" }) return
            Thread.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("System window transitions did not settle: $transitions")
    }

    /**
     * PiP entry is accepted only from RESUMED; on API 33+ shell transitions earlier entry
     * returns false by design, so await RESUMED and idle transitions first.
     */
    private fun enterPip(fixture: OfflineWatchFixture, tag: String) {
        fixture.await { fixture.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        // RESUMED and orientation arrive before the shell rotation ends; Android 15 aborts a concurrent PiP request.
        awaitShellTransitionsIdle()
        var accepted = false
        var lifecycleState: Lifecycle.State? = null
        var pip = false
        var surface = false
        var pinned = -1
        fixture.instrumentation.runOnMainSync {
            lifecycleState = fixture.activity.lifecycle.currentState
            pip = fixture.activity.isInPictureInPictureMode
            surface = fixture.surface() != null
            accepted = fixture.activity.enterPictureInPictureMode(PictureInPictureParams.Builder().build())
        }
        if (!accepted) {
            pinned = runCatching {
                fixture.instrumentation.uiAutomation.windows.count { it.isInPictureInPictureMode }
            }.getOrDefault(-1)
            val stacks = DeviceEvidence.shell("dumpsys activity activities | grep -iE 'pin|pip'")
            DeviceEvidence.captureScene("native-pip-$tag-rejected")
            DeviceEvidence.writeJson("native-pip-$tag-rejected.json",
                """{"tag":"$tag","lifecycle":"$lifecycleState","pip":$pip,"surface":$surface,"pinnedWindows":$pinned,
                   "engine":"${fixture.engine.snapshot.value}","stacks":"${stacks.replace("\"", "'").trim()}"}""")
        }
        assertTrue("$tag: activity(state=$lifecycleState, pip=$pip, surface=$surface, pinnedWindows=$pinned) was refused PiP entry", accepted)
        fixture.await { fixture.activity.isInPictureInPictureMode }
        awaitShellTransitionsIdle()
    }

    @Test fun lockingScreenKeepsBackgroundPlayback() {
        assumeTrue(Build.VERSION.SDK_INT >= 26)
        OfflineWatchFixture("pipLock0001").use { fixture ->
            fixture.prefs.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
            try {
                fixture.launch()
                enterPip(fixture, "lock-first")
                fixture.await { fixture.activity.isInPictureInPictureMode }
                DeviceEvidence.shell("input keyevent 223") // KEYCODE_SLEEP, not a PiP dismissal.
                fixture.await { !fixture.app.getSystemService(PowerManager::class.java).isInteractive &&
                    !fixture.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
                fixture.instrumentation.runOnMainSync {
                    assertEquals("Locking must retain the watch session", fixture.id, fixture.engine.snapshot.value.videoId)
                    assertTrue("Background audio must continue", fixture.engine.snapshot.value.isPlaying)
                    assertTrue(fixture.model.uiState.value.visible)
                }
            } finally {
                DeviceEvidence.shell("input keyevent 224")
                DeviceEvidence.shell("wm dismiss-keyguard")
            }
        }
    }

    @Test fun expandAndRotationKeepPlayingButClosingStopsWithEitherBackgroundSetting() {
        assumeTrue(Build.VERSION.SDK_INT >= 26)
        for (background in listOf(false, true)) OfflineWatchFixture("pipWatch001").use { fixture ->
            fixture.prefs.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, background)
            fixture.launch()
            fun enter(tag: String) = enterPip(fixture, tag)
            enter("round-$background-first")
            systemPipAction(fixture, "expand_button")
            // Requesting orientation while the exit transition still runs loses the request on shell-transition devices.
            fixture.await { fixture.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !fixture.activity.isInPictureInPictureMode && fixture.engine.snapshot.value.isPlaying }
            awaitShellTransitionsIdle()
            fixture.instrumentation.runOnMainSync { fixture.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            fixture.await { fixture.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                fixture.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && fixture.engine.snapshot.value.isPlaying }
            awaitShellTransitionsIdle()
            fixture.instrumentation.runOnMainSync { fixture.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            fixture.await { fixture.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                fixture.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT && fixture.engine.snapshot.value.isPlaying }
            enter("round-$background-rotated")
            systemPipAction(fixture, "dismiss")
            try {
                fixture.await { !fixture.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                    !fixture.engine.snapshot.value.isPlaying && !fixture.model.uiState.value.visible }
            } catch (failure: AssertionError) {
                DeviceEvidence.captureScene("native-pip-dismiss-stuck")
                throw failure
            }
            val notificationId = PlaybackService::class.java.getDeclaredField("NOTIFICATION_ID").apply { isAccessible = true }.getInt(null)
            fixture.await { fixture.app.getSystemService(NotificationManager::class.java).activeNotifications.none { it.id == notificationId } }
            assertNull(fixture.engine.snapshot.value.videoId)
            fixture.instrumentation.runOnMainSync {
                assertFalse("Closing PiP must hide the native player", fixture.model.uiState.value.visible)
            }
        }
    }

    private fun systemPipAction(fixture: OfflineWatchFixture, controlId: String) {
        // PiP mode can precede the shell/menu transaction becoming idle; use the real menu button.
        awaitShellTransitionsIdle()
        val menuAttemptStarted = SystemClock.elapsedRealtime()
        val automation = fixture.instrumentation.uiAutomation
        val previousFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        try {
            fun nodes(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
                listOf(node) + (0 until node.childCount).flatMap { index -> node.getChild(index)?.let(::nodes).orEmpty() }
            var control: AccessibilityNodeInfo? = null
            var opened = false
            var controls = ""
            var pipWindow = ""
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (control == null && SystemClock.elapsedRealtime() < deadline) {
                val windows = automation.windows
                val windowNodes = windows.mapNotNull { it.root }.flatMap(::nodes)
                controls = windowNodes.filter { it.isClickable }.joinToString { "${it.viewIdResourceName}:${it.contentDescription}" }
                control = windowNodes.firstOrNull {
                    it.isClickable && it.isEnabled && it.isVisibleToUser &&
                        it.viewIdResourceName?.startsWith("com.android.") == true &&
                        it.viewIdResourceName?.substringAfterLast('/') == controlId
                }
                val pinned = windows.firstOrNull { it.isInPictureInPictureMode }
                val root = pinned?.root
                val bounds = Rect().also { pinned?.getBoundsInScreen(it) }
                pipWindow = "bounds=$bounds root=${root?.className} actions=${root?.actionList}"
                if (control == null && !opened && root != null) {
                    // Android's PiP a11y root CLICK shows the system menu; bounds may still describe the
                    // host during a transition, so coordinate taps can't prove the menu opened.
                    if (root.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) {
                        opened = root.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                }
                if (control == null) Thread.sleep(50)
            }
            if (control == null) {
                DeviceEvidence.captureScene("native-pip-$controlId-missing")
                val directory = File(fixture.app.filesDir, "device-evidence").apply { mkdirs() }
                runCatching {
                    automation.takeScreenshot()?.let { bitmap ->
                        File(directory, "pip-menu-$controlId-missing.png").outputStream().use {
                            bitmap.compress(PNG, 100, it)
                        }
                        bitmap.recycle()
                    }
                }
                File(directory, "pip-menu-$controlId-shell.txt").writeText(
                    DeviceEvidence.shell("dumpsys activity service com.android.systemui/.SystemUIService WMShell"))
                File(directory, "pip-menu-$controlId-windows.txt").writeText(
                    DeviceEvidence.shell("dumpsys window windows"))
            }
            assertNotNull("System PiP $controlId control missing (pip=${fixture.activity.isInPictureInPictureMode}, opened=$opened, $pipWindow, controls=$controls)", control)
            assertTrue(control!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = previousFlags }
        }
    }
}
