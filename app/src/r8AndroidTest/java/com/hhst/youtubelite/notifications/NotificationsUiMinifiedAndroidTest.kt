package com.hhst.youtubelite.notifications

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.player.sponsor.R8VerificationRunner
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

class NotificationsUiMinifiedAndroidTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val target get() = instrumentation.targetContext
    private val evidence = JSONArray()
    private var phase = "you"

    @Test fun youBellOpensNativeInboxAndReturns() {
        val args = InstrumentationRegistry.getArguments()
        val nonEmpty = args.getString("network") == "1" && args.getString("minifiedNotificationsNonEmpty") == "1"
        assumeTrue(nonEmpty || args.getString("minifiedNotificationsUi") == "1")
        val expected = if (nonEmpty) (instrumentation as R8VerificationRunner).notificationExpectedMessages() else emptyArray()
        val report = JSONObject().put("nonEmptyAccount", nonEmpty).put("expectedRows", expected.size)
            .put("renderedRows", 0).put("interactionsSent", 0)
        val monitor = instrumentation.addMonitor("com.hhst.youtubelite.notifications.NotificationsActivity", null, false)
        var you: Activity? = null
        var inbox: Activity? = null
        try {
            val openedYou = instrumentation.startActivitySync(Intent()
                .setClassName(target.packageName, "com.hhst.youtubelite.library.YouActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            you = openedYou
            val bellTitle = string("settings_notifications")
            val bell = awaitNode { isBell(it, bellTitle) }
            record("bell_visible")
            if (nonEmpty) finishSavedSignIn()

            phase = "bell_click"
            click(bell)
            inbox = monitor.waitForActivityWithTimeout(15_000) ?: fail("native_inbox_missing")
            record("native_inbox_opened")

            if (nonEmpty) {
                phase = "authenticated_inbox"
                val matches = (instrumentation as R8VerificationRunner).notificationFixtureAccountIndexMatches()
                report.put("fixtureAccountIndexMatches", matches)
                if (!matches || expected.size < 2) fail("account_fixture_invalid")
                val rows = mutableSetOf<Rect>()
                expected.forEach { message ->
                    val text = awaitNode(90_000) { it.text?.toString()?.contains(message) == true }
                    val clickable = clickableParent(text) ?: fail("notification_detail_unreachable")
                    val bounds = Rect().also(clickable::getBoundsInScreen)
                    if (bounds.isEmpty || !rows.add(bounds)) fail("notification_rows_not_distinct")
                    report.put("renderedRows", rows.size)
                }
                record("native_server_rows_visible")
            } else {
                phase = "anonymous_inbox"
                awaitNode { it.text?.toString() == string("ui_sign_in_to_continue") }
                val signIn = awaitNode { it.text?.toString() == string("ui_sign_in") }
                if (!hasClickableParent(signIn)) fail("sign_in_unreachable")
                record("native_sign_in_visible")
            }
            val back = awaitNode { it.contentDescription?.toString() == string("a11y_back") }

            phase = "return_you"
            click(back)
            awaitNode { isBell(it, bellTitle) }
            if (openedYou.isFinishing || openedYou.isDestroyed) fail("you_not_retained")
            record("you_returned")
        } catch (_: Throwable) {
            record("ui_step_failed")
            throw AssertionError("Minified notifications UI failed at $phase; see minified-notifications-ui.json")
        } finally {
            val json = report.put("scenarios", evidence).toString(2)
            File(target.filesDir, "device-evidence").apply { mkdirs() }
                .resolve("minified-notifications-ui.json").writeText(json)
            instrumentation.sendStatus(0, Bundle().apply { putString("notificationsUiEvidence", json) })
            instrumentation.runOnMainSync {
                inbox?.finish()
                you?.finish()
            }
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun finishSavedSignIn() {
        val pending = string("ui_finishing_sign_in")
        val failed = string("ui_something_went_wrong_please_try_again")
        val retry = string("retry")
        val deadline = SystemClock.uptimeMillis() + 60_000
        var retried = false
        while (SystemClock.uptimeMillis() < deadline) {
            if (find { it.text?.toString() == failed } != null) {
                if (retried) fail("saved_session_retry_failed")
                val button = awaitNode { it.text?.toString() == retry }
                click(button)
                retried = true
                record("saved_session_retry_requested")
                val transitionDeadline = SystemClock.uptimeMillis() + 5_000
                while (find { it.text?.toString() == failed } != null &&
                    find { it.text?.toString() == pending } == null &&
                    SystemClock.uptimeMillis() < transitionDeadline) SystemClock.sleep(16)
            } else if (find { it.text?.toString() == pending } == null) {
                record("saved_session_ready")
                return
            } else SystemClock.sleep(100)
        }
        fail("saved_session_restore_timeout")
    }

    private fun isBell(node: AccessibilityNodeInfo, title: String): Boolean {
        val description = node.contentDescription?.toString() ?: return false
        return description == title || description.startsWith("$title: ")
    }

    private fun click(node: AccessibilityNodeInfo) {
        var candidate: AccessibilityNodeInfo? = node
        while (candidate != null) {
            if (candidate.isEnabled && candidate.isClickable && candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            candidate = candidate.parent
        }
        fail("click_rejected")
    }

    private fun hasClickableParent(node: AccessibilityNodeInfo): Boolean {
        return clickableParent(node) != null
    }

    private fun clickableParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var candidate: AccessibilityNodeInfo? = node
        while (candidate != null) {
            if (candidate.isEnabled && candidate.isClickable) return candidate
            candidate = candidate.parent
        }
        return null
    }

    private fun awaitNode(timeoutMs: Long = 15_000, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            find(predicate)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("node_missing")
    }

    private fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        if (root.packageName?.toString() != target.packageName) return null
        fun walk(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && predicate(node)) return node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> walk(child)?.let { return it } }
            }
            return null
        }
        return walk(root)
    }

    private fun string(name: String): String {
        val id = target.resources.getIdentifier(name, "string", target.packageName)
        if (id == 0) fail("resource_missing")
        return target.getString(id)
    }

    private fun record(code: String) {
        evidence.put(JSONObject().put("scenario", phase).put("code", code))
    }

    private fun fail(code: String): Nothing {
        record(code)
        throw AssertionError("Minified notifications UI: $code")
    }
}
