package com.hhst.youtubelite.home

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.hhst.youtubelite.R
import com.hhst.youtubelite.home.domain.HomeAction
import com.hhst.youtubelite.home.domain.HomeContent
import com.hhst.youtubelite.home.domain.HomeUiState
import com.hhst.youtubelite.home.presentation.HomeScreen
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HomeChipLocalizationAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun localizedNativeChipsDispatchStableIdsAndLeaveUnknownTitlesUntouched() {
        val configuration = Configuration(compose.activity.resources.configuration).apply { setLocale(Locale.FRENCH) }
        val localized = compose.activity.createConfigurationContext(configuration)
        val routes = listOf("All" to R.string.download_filter_all, "Music" to R.string.ui_music,
            "Gaming" to R.string.ui_gaming, "Live" to R.string.ui_live, "News" to R.string.ui_news,
            "Sports" to R.string.ui_sports)
        val customTitle = "My channel's music"
        val actions = mutableListOf<HomeAction>()
        assertNotEquals("Music", localized.getString(R.string.ui_music))
        compose.setContent {
            CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration) {
                HomeScreen(HomeUiState(chips = routes.map { it.first } + customTitle, content = HomeContent.Loading),
                    { actions += it })
            }
        }
        for ((route, resource) in routes) {
            val label = localized.getString(resource)
            compose.onNodeWithTag("home-chips").performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performClick()
            assertEquals(HomeAction.SelectChip(route), actions.last())
        }
        compose.onNodeWithTag("home-chips").performScrollToNode(hasText(customTitle))
        compose.onNodeWithText(customTitle).performClick()
        assertEquals(HomeAction.SelectChip(customTitle), actions.last())
    }
}
