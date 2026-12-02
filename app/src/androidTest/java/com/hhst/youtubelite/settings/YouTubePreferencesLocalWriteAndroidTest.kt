package com.hhst.youtubelite.settings

import androidx.activity.ComponentActivity
import android.view.View
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.geometry.Offset
import com.hhst.youtubelite.data.media.*
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.settings.domain.*
import com.hhst.youtubelite.settings.presentation.YouTubePreferencesScreen
import com.hhst.youtubelite.ui.theme.AppTheme
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.io.IOException

class YouTubePreferencesLocalWriteAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun signInFixture() {
        MediaSession.initialize(MemoryAuthStore())
        MediaSession.completeSignIn(WebSession("SAPISID=local-pref-fixture"),object:HttpClient {
            override fun execute(request:HttpRequest)=HttpReply(200,
                """{"accountItem":{"accountId":"prefs","accountName":{"simpleText":"Preferences fixture"},"isSelected":true}}""")
        })
    }
    @After fun restoreIdentity() {
        val preferences=GlobalContext.get().get<ExtensionManager>()
        MediaSession.initialize(PreferencesAuthStore(compose.activity)) { preferences.isEnabled(PreferenceKeys.PRIVATE_BROWSING) }
    }
    private fun page(a:Boolean=false,b:Boolean=false)=YouTubePreferencesPage(YouTubePreferencesSection.Privacy,
        listOf(YouTubePreferenceGroup("",listOf(YouTubePreference.Toggle("a","First preference","",a),
            YouTubePreference.Toggle("b","Second preference","",b)))))
    private class Repository(val initial:YouTubePreferencesPage):YouTubePreferencesRepository {
        val a=CompletableDeferred<YouTubePreferencesPage>();val b=CompletableDeferred<YouTubePreferencesPage>()
        val calls=mutableListOf<String>()
        val loads=mutableListOf<YouTubePreferencesSection>()
        override suspend fun load(section:YouTubePreferencesSection):YouTubePreferencesPage {
            loads+=section;return initial.copy(section=section)
        }
        override suspend fun setToggle(key:String,enabled:Boolean):YouTubePreferencesPage {
            calls+=key;return (if(key=="a") a else b).await()
        }
        override suspend fun select(key:String,choiceKey:String):YouTubePreferencesPage=error("Not used")
    }
    private fun render(repository:Repository) {
        compose.setContent { AppTheme { YouTubePreferencesScreen(repository,{}) } }
        compose.waitForIdle()
    }
    @Test fun secondFieldRemainsAvailableAndLateFirstResponseCannotUndoIt() = concurrent(secondFirst=true)
    @Test fun firstFieldFinishingFirstDoesNotUnlockOrOverwriteTheSecondRequest() = concurrent(secondFirst=false)
    private fun concurrent(secondFirst:Boolean) {
        val repository=Repository(page());render(repository)
        compose.onNodeWithTag("youtube-preference-a").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("youtube-preference-b").assertIsEnabled()
        compose.onNodeWithTag("youtube-preferences-tab-Notifications").assertIsEnabled()
        compose.onNodeWithTag("youtube-preferences-loading").assertDoesNotExist()
        compose.onNodeWithTag("youtube-preference-b").performClick()
        compose.waitForIdle()
        assertEquals(listOf("a","b"),repository.calls)
        compose.onNodeWithTag("youtube-preference-pending-a").assertIsDisplayed()
        compose.onNodeWithTag("youtube-preference-pending-b").assertIsDisplayed()
        compose.runOnIdle { if(secondFirst) repository.b.complete(page(b=true)) else repository.a.complete(page(a=true)) }
        compose.waitForIdle()
        compose.onNodeWithTag(if(secondFirst) "youtube-preference-a" else "youtube-preference-b").assertIsNotEnabled()
        compose.runOnIdle { if(secondFirst) repository.a.complete(page(a=true)) else repository.b.complete(page(b=true)) }
        compose.waitForIdle()
        compose.onNodeWithTag("youtube-preference-a").assertIsOn().assertIsEnabled()
        compose.onNodeWithTag("youtube-preference-b").assertIsOn().assertIsEnabled()
    }
    @Test fun failedMutationKeepsVisibleConfirmedControlsAndDoesNotReplayTheWrite() {
        val repository=Repository(page(b=true));render(repository)
        compose.onNodeWithTag("youtube-preference-a").performClick()
        compose.waitForIdle()
        compose.runOnIdle { repository.a.completeExceptionally(IOException("Connection lost")) }
        compose.waitForIdle()
        compose.onNodeWithTag("youtube-preference-a").assertIsOff().assertIsEnabled()
        compose.onNodeWithTag("youtube-preference-b").assertIsOn().assertIsEnabled()
        compose.onNodeWithTag("youtube-preference-pending-a").assertDoesNotExist()
        assertEquals(listOf("a"),repository.calls)
    }

    @Test fun contentAreaTabsFollowTheHeldFingerAndReturningDoesNotReloadTheSection() {
        val repository=Repository(page());render(repository)
        val rtl = compose.activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val direction = if (rtl) 1f else -1f
        assertEquals(listOf(YouTubePreferencesSection.Privacy),repository.loads)
        val pager=compose.onNodeWithTag("youtube-preferences-pages")
        val page=compose.onNodeWithTag("youtube-preferences-content-Privacy")
        val before=page.fetchSemanticsNode().positionInRoot.x
        var held=false
        try {
            pager.performTouchInput { down(Offset(width*(if (rtl) .15f else .85f),height*.55f));moveBy(Offset(width*.25f*direction,0f),120) }
            held=true
            compose.waitForIdle()
            assertTrue((page.fetchSemanticsNode().positionInRoot.x - before) * direction > 40f)
            compose.onNodeWithTag("youtube-preferences-tab-Privacy").assertIsSelected()
            pager.performTouchInput { moveBy(Offset(width*.4f*direction,0f),120);up() }
            held=false
            compose.waitForIdle()
            compose.onNodeWithTag("youtube-preferences-tab-Notifications").assertIsSelected()
            assertEquals(listOf(YouTubePreferencesSection.Privacy,YouTubePreferencesSection.Notifications),repository.loads)
        } finally { if(held) pager.performTouchInput { cancel() } }
        pager.performTouchInput { if (rtl) swipeLeft() else swipeRight() }
        compose.waitForIdle()
        compose.onNodeWithTag("youtube-preferences-tab-Privacy").assertIsSelected()
        assertEquals("Returning to an already loaded section keeps its content",2,repository.loads.size)
    }
}
