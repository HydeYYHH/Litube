package com.hhst.youtubelite.settings.domain

enum class YouTubePreferencesSection { Privacy, Notifications }

data class YouTubePreferenceRun(val text: String, val url: String? = null)

sealed interface YouTubePreference {
    val key: String
    val title: String

    data class Toggle(
        override val key: String,
        override val title: String,
        val summary: String,
        val enabled: Boolean,
        val summaryRuns: List<YouTubePreferenceRun> = emptyList(),
    ) : YouTubePreference

    data class Selection(override val key: String, override val title: String,
        val choices: List<Choice>) : YouTubePreference

    data class Choice(val key: String, val label: String, val selected: Boolean)
}

data class YouTubePreferenceGroup(val title: String, val preferences: List<YouTubePreference>)
data class YouTubePreferencesPage(val section: YouTubePreferencesSection, val groups: List<YouTubePreferenceGroup>)

interface YouTubePreferencesRepository {
    suspend fun load(section: YouTubePreferencesSection): YouTubePreferencesPage
    suspend fun setToggle(key: String, enabled: Boolean): YouTubePreferencesPage
    suspend fun select(key: String, choiceKey: String): YouTubePreferencesPage
}
