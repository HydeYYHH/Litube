package com.hhst.youtubelite.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class VoiceSearchResultAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val microphone: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun aPlatformRecognitionResultOpensTheSearchResultsWithTheTrimmedQuery() = withRecognizer {
        launch().use { host ->
            // The fixture scene suppresses external entry actions; invoke the same native handler.
            host.onActivity { it.openVoiceSearch() }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("search-query").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("search-query").assertTextEquals(FixtureRecognitionService.QUERY)
        }
    }

    @Test fun cancellingRecognitionKeepsTheTypedQueryAndIgnoresLateResults() = withRecognizer {
        launch().use { host ->
            compose.onAllNodesWithContentDescription(instrumentation.targetContext.getString(R.string.a11y_search_youtube))
                .onFirst().performClick()
            compose.onNodeWithTag("search-input").performTextInput("keep typed query")
            host.onActivity { it.openVoiceSearch() }
            onView(withId(android.R.id.button2)).perform(click())
            SystemClock.sleep(1_800L)
            compose.onNodeWithTag("search-input").assertTextEquals("keep typed query")
            compose.onAllNodesWithTag("search-query").assertCountEquals(0)
            host.onActivity { assertTrue(it.hasWindowFocus()) }
        }
    }

    private fun launch() = ActivityScenario.launch<HomeActivity>(
        Intent(instrumentation.targetContext, HomeActivity::class.java)
            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true))

    private fun withRecognizer(test: () -> Unit) {
        val testPackage = instrumentation.context.packageName
        val component = "$testPackage/${FixtureRecognitionService::class.java.name}"
        val previous = shell("settings get secure voice_recognition_service")
        require(previous == "null" || previous.matches(Regex("[A-Za-z0-9_./]+")))
        val wasGranted = instrumentation.context.packageManager.checkPermission(Manifest.permission.RECORD_AUDIO, testPackage) ==
            PackageManager.PERMISSION_GRANTED
        try {
            if (!wasGranted) shell("pm grant $testPackage android.permission.RECORD_AUDIO")
            shell("settings put secure voice_recognition_service $component")
            val services = instrumentation.targetContext.packageManager
                .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            assertTrue(services.any { it.serviceInfo.packageName == testPackage &&
                it.serviceInfo.name == FixtureRecognitionService::class.java.name })
            assertTrue(SpeechRecognizer.isRecognitionAvailable(instrumentation.targetContext))
            test()
        } finally {
            shell(if (previous == "null") "settings delete secure voice_recognition_service"
                  else "settings put secure voice_recognition_service $previous")
            if (!wasGranted) shell("pm revoke $testPackage android.permission.RECORD_AUDIO")
        }
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }
}
