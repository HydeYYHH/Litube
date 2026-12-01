package com.hhst.youtubelite.notifications

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.ui.design.AppTheme
import com.liskovsoft.youtubeapi.videoinfo.V2.Notice
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticeDestination
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticePage
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NotificationsScreenAndroidTest {
    @get:Rule val compose = createComposeRule()
    private val models = mutableListOf<NotificationsViewModel>()
    private val previousRules = KeywordFilters.state.value.rules

    @Before fun setup() {
        compose.runOnUiThread { KeywordFilters.update(KeywordFilterRules()) }
    }

    @After fun cleanup() {
        compose.runOnUiThread {
            models.forEach { it.viewModelScope.cancel() }
            KeywordFilters.update(previousRules)
        }
    }

    @Test fun theAnonymousInboxOffersTheExistingWebSignInFlow() {
        var signIns = 0
        compose.setContent {
            AppTheme { NotificationsScreen(NotificationsUiState(false, 1), {}, { signIns++ }, {}, {}, {}, {}, {}, {}) }
        }
        compose.onNodeWithTag("notifications-signed-out").assertIsDisplayed()
        compose.onNodeWithText(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.ui_sign_in)).performClick()
        assertEquals(1, signIns)
    }

    @Test fun supportedDismissalAndPagingRetryRemainNativeActions() {
        var hides = 0
        var pages = 0
        val notice = Notice("aaaaaaaaaaa", "Fixture update", null, null, "Now", null, "fixture-hide", id = "fixture", read = false)
        compose.setContent {
            AppTheme { NotificationsScreen(NotificationsUiState(true, 1, notices = listOf(notice), loaded = true,
                nextKey = "fixture-next", moreFailed = true),
                {}, {}, {}, { pages++ }, {}, {}, { hides++ }, {}) }
        }
        compose.onNodeWithTag("notification-0").assertIsDisplayed()
        compose.onNodeWithTag("notification-unread-0", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("notification-hide-0").performClick()
        compose.onNodeWithText(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.retry)).performClick()
        assertEquals(1, hides)
        assertEquals(1, pages)
    }

    @Test fun aPostRowOpensItsContentWhileItsSeparateCloseButtonOnlyDismissesIt() {
        var opened: Notice? = null
        var dismissed: Notice? = null
        val notice = Notice(null, "Fixture post", null, null, "Now", null, "fixture-hide",
            id = "fixture-post", destination = NoticeDestination.Post("UgkxFixture123", null))
        compose.setContent {
            AppTheme { NotificationsScreen(NotificationsUiState(true, 1, notices = listOf(notice), loaded = true),
                {}, {}, {}, {}, { opened = it }, {}, { dismissed = it }, {}) }
        }
        compose.onNodeWithTag("notification-open-0").assertIsDisplayed().assertHasClickAction().performClick()
        assertEquals(notice, opened)
        opened = null
        compose.onNodeWithTag("notification-hide-0").assertContentDescriptionEquals(
            InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.verification_banner_dismiss))
            .performClick()
        assertEquals(notice, dismissed)
        assertEquals(null, opened)
    }

    @Test fun blankIdsKeepSeparateRowsAndAnUnrelatedPendingEventDoesNotDisableTheirActions() {
        val first = Notice(null, "Matching summary", null, null, "Now", null, "hide-first", id = "")
        val second = first.copy(hideKey = "hide-second")
        var dismissed: Notice? = null
        compose.setContent {
            AppTheme { NotificationsScreen(NotificationsUiState(true, 1, notices = listOf(first, second),
                loaded = true, pending = setOf(first)), {}, {}, {}, {}, {}, {}, { dismissed = it }, {}) }
        }
        compose.onNodeWithTag("notification-0").assertIsDisplayed()
        compose.onNodeWithTag("notification-1").assertIsDisplayed()
        compose.onNodeWithTag("notification-hide-0").assertDoesNotExist()
        compose.onNodeWithTag("notification-hide-1").performClick()
        assertEquals(second, dismissed)
    }

    @Test fun approachingTheLastRowsLoadsTheNextPageWithoutAPagingClick() {
        val calls = CopyOnWriteArrayList<String?>()
        val initial = (0 until 40).map { item("notice-$it") }
        val repository = object : InboxRepository() {
            override suspend fun page(generation: Long, continuation: String?): NoticePage {
                calls += continuation
                return if (continuation == null) NoticePage(initial, "next")
                else NoticePage((40 until 43).map { item("notice-$it") }, null)
            }
        }
        val model = model(repository)
        show(model)
        compose.waitForIdle()
        assertEquals(listOf<String?>(null), calls.toList())
        compose.onNodeWithTag("notifications-list").performScrollToIndex(37)
        compose.waitUntil(5_000) { model.uiState.value.notices.size == 43 && model.uiState.value.nextKey == null }
        compose.onNodeWithTag("notifications-list").performScrollToIndex(42)
        compose.onNodeWithTag("notification-42").assertIsDisplayed()
        assertEquals(listOf(null, "next"), calls.toList())
    }

    @Test fun fullyFilteredPagesContinueUntilTheNextVisibleNotification() {
        val calls = CopyOnWriteArrayList<String?>()
        val repository = object : InboxRepository() {
            override suspend fun page(generation: Long, continuation: String?): NoticePage {
                calls += continuation
                return when (continuation) {
                    null -> NoticePage(listOf(item("first", "Muted initial")), "first")
                    "first" -> NoticePage(listOf(item("second", "Muted continuation")), "second")
                    "second" -> NoticePage(listOf(item("visible", "Visible update")), null)
                    else -> error("Unexpected fixture cursor")
                }
            }
        }
        compose.runOnUiThread { KeywordFilters.update(KeywordFilterRules(true, listOf("muted"))) }
        val model = model(repository)
        show(model)
        compose.waitUntil(5_000) { model.uiState.value.notices.singleOrNull()?.id == "visible" }
        compose.onNodeWithTag("notification-0").assertIsDisplayed()
        assertEquals(listOf(null, "first", "second"), calls.toList())
        assertEquals(null, model.uiState.value.nextKey)
    }

    @Test fun automaticPaginationStopsOnFailureUntilTheNativeRetryIsClicked() {
        val calls = CopyOnWriteArrayList<String?>()
        var rejectNext = true
        val repository = object : InboxRepository() {
            override suspend fun page(generation: Long, continuation: String?): NoticePage {
                calls += continuation
                if (continuation == null) return NoticePage(listOf(item("initial")), "next")
                if (rejectNext) {
                    rejectNext = false
                    error("Fixture page failure")
                }
                return NoticePage(listOf(item("next")), null)
            }
        }
        val model = model(repository)
        show(model)
        compose.waitUntil(5_000) { model.uiState.value.moreFailed }
        compose.onNodeWithTag("notifications-next-error").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(listOf(null, "next"), calls.toList())
        compose.onNodeWithText(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.retry)).performClick()
        compose.waitUntil(5_000) { model.uiState.value.notices.size == 2 && model.uiState.value.nextKey == null }
        assertEquals(listOf(null, "next", "next"), calls.toList())
        compose.onNodeWithTag("notification-1").assertIsDisplayed()
    }

    private fun model(repository: NotificationsRepository): NotificationsViewModel {
        lateinit var result: NotificationsViewModel
        compose.runOnUiThread {
            result = NotificationsViewModel(repository, true, 1)
            models += result
        }
        return result
    }

    private fun show(model: NotificationsViewModel) {
        compose.setContent {
            val state by model.uiState.collectAsState()
            AppTheme { NotificationsScreen(state, {}, {}, model::refresh, model::next, model::open,
                model::markRead, model::hide, model::retryAction) }
        }
    }

    private fun item(id: String, title: String = "Fixture update") =
        Notice(null, title, null, null, "Now", null, null, id = id)

    private open class InboxRepository : NotificationsRepository {
        override suspend fun count(generation: Long) = 0L
        override suspend fun page(generation: Long, continuation: String?) = NoticePage(emptyList(), null)
        override suspend fun markRead(notice: Notice, generation: Long) = Unit
        override suspend fun hide(notice: Notice, generation: Long) = Unit
    }
}
