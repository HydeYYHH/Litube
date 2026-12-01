package com.hhst.youtubelite.navigation

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.home.domain.HomeAction
import com.hhst.youtubelite.library.YouActivity
import com.hhst.youtubelite.music.MusicActivity
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.subscriptions.SubscriptionsActivity
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsContent
import com.hhst.youtubelite.ui.NativeActivity
import com.hhst.youtubelite.ui.components.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class FirstScreenRoutingAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun contentNotificationsTabNavigationAndRestorationDoNotUseThePreference() {
        val launcher = launcherIntent()
        assertTrue(FirstScreenRouting.isFreshLauncher(launcher, restored = false, taskRoot = true))
        assertFalse(FirstScreenRouting.isFreshLauncher(launcher, restored = true, taskRoot = true))
        assertFalse(FirstScreenRouting.isFreshLauncher(launcher, restored = false, taskRoot = false))
        val explicitEntries = listOf(
            Intent(context, HomeActivity::class.java), // Explicit notification or internal entry.
            Intent(launcher).setAction(Intent.ACTION_VIEW).setData(Uri.parse("https://youtu.be/dQw4w9WgXcQ")),
            Intent(launcher).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "https://youtu.be/dQw4w9WgXcQ"),
            Intent(launcher).putExtra(NativeActivity.EXTRA_TAB_NAVIGATION, true),
            Intent(launcher).putExtra(HomeActivity.EXTRA_DEFER_HOME, true),
            Intent(launcher).putExtra(Intent.EXTRA_TEXT, "shared content"),
            Intent(launcher).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY),
            Intent(launcher).removeLauncherCategory(),
        )
        explicitEntries.forEach { entry ->
            assertFalse(entry.toString(), FirstScreenRouting.isFreshLauncher(entry, restored = false, taskRoot = true))
        }
    }

    @Test fun eachColdLauncherUsesItsSelectedDestinationWithoutLoadingHomeFirst() {
        withOriginalPreference { manager ->
            for (screen in MainTab.entries) {
                instrumentation.runOnMainSync { manager.setFirstScreen(screen) }
                val target = when (screen) {
                    MainTab.Home -> HomeActivity::class.java
                    MainTab.Music -> MusicActivity::class.java
                    MainTab.Shorts -> ShortsActivity::class.java
                    MainTab.Subscriptions -> SubscriptionsActivity::class.java
                    MainTab.You -> YouActivity::class.java
                }
                val monitor = instrumentation.addMonitor(target.name, null, false)
                val homeMonitor = if (screen != MainTab.Home)
                    instrumentation.addMonitor(HomeActivity::class.java.name, null, false) else null
                var activity: Activity? = null
                try {
                    context.startActivity(launcherIntent().addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    activity = monitor.waitForActivityWithTimeout(10_000)
                    assertNotNull("Launcher did not open $screen", activity)
                    instrumentation.waitForIdleSync()
                    instrumentation.runOnMainSync {
                        assertEquals(target, activity!!.javaClass)
                        assertTrue("The selected screen must become the task root", activity!!.isTaskRoot)
                        if (screen == MainTab.Subscriptions) {
                            val state = (activity as SubscriptionsActivity).subscriptionsViewModel.uiState.value
                            assertFalse(state.signedIn)
                            assertTrue(state.content is SubscriptionsContent.SignedOut)
                        }
                        homeMonitor?.lastActivity?.let { home ->
                            assertTrue("Home feed was initialized before redirecting",
                                runCatching { (home as HomeActivity).homeViewModel }.isFailure)
                        }
                    }
                } finally {
                    instrumentation.runOnMainSync { activity?.finishAndRemoveTask() }
                    instrumentation.removeMonitor(monitor)
                    homeMonitor?.let(instrumentation::removeMonitor)
                }
            }
        }
    }

    @Test fun changingThePreferenceDoesNotHijackHomeRecreationOrAnExistingLauncherIntent() {
        withOriginalPreference { manager ->
            instrumentation.runOnMainSync { manager.setFirstScreen(MainTab.Home) }
            ActivityScenario.launch<HomeActivity>(launcherIntent()).use { host ->
                host.onActivity { it.homeViewModel.onAction(HomeAction.QueryChanged("retained query")) }
                instrumentation.runOnMainSync { manager.setFirstScreen(MainTab.You) }
                host.recreate()
                host.onActivity { assertEquals("retained query", it.homeViewModel.uiState.value.query) }
                val monitor = instrumentation.addMonitor(YouActivity::class.java.name, null, false)
                try {
                    host.onActivity { activity ->
                        activity.startActivity(launcherIntent().addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    }
                    instrumentation.waitForIdleSync()
                    host.onActivity {
                        assertFalse(it.isFinishing)
                        assertEquals("retained query", it.homeViewModel.uiState.value.query)
                    }
                    assertEquals("A launcher intent on an existing activity changed screens", 0, monitor.hits)
                } finally { instrumentation.removeMonitor(monitor) }
            }
        }
    }

    private fun launcherIntent() = Intent(context, HomeActivity::class.java)
        .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
        .putExtra(HomeActivity.EXTRA_SIGNED_IN, false)

    private fun Intent.removeLauncherCategory(): Intent = apply { removeCategory(Intent.CATEGORY_LAUNCHER) }

    private fun withOriginalPreference(block: (ExtensionManager) -> Unit) {
        val manager = GlobalContext.get().get<ExtensionManager>()
        val original = manager.firstScreen()
        try { block(manager) }
        finally { instrumentation.runOnMainSync { manager.setFirstScreen(original) } }
    }
}
