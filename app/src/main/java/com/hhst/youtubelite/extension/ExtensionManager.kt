package com.hhst.youtubelite.extension

import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.content.normalizeKeywordLines
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.theme.ThemeMode

/** [PrefStore]-backed toggle store under the `preferences:` prefix. */
class ExtensionManager(private val store: PrefStore) {

    init {
        seedDefaults()
        publishKeywordFilter()
        AppLog.registerSnapshot("controlled_settings") { allPreferences() + mapOf("haptic_strength" to hapticStrength()) }
    }

    private val listeners = mutableListOf<(String) -> Unit>()

    /** Notifies [listener] whenever a toggle actually flips; listeners that touch WebView must hop to the main thread themselves. */
    fun addOnChangedListener(listener: (String) -> Unit) {
        synchronized(listeners) { listeners += listener }
    }

    fun removeOnChangedListener(listener: (String) -> Unit) {
        synchronized(listeners) { listeners -= listener }
    }

    private fun notifyChanged(key: String) {
        val toCall = synchronized(listeners) { listeners.toList() }
        toCall.forEach {
            runCatching { it(key) }
                .onFailure { AppLog.event(AppLog.Category.EXTENSION, "preference_listener_failed", mapOf("key" to key.takeIf { it in PreferenceKeys.DEFAULTS || it == "*" }), it) }
        }
    }

    fun isEnabled(key: String): Boolean {
        val pref = prefKey(key)
        val default = PreferenceKeys.DEFAULTS[key] == true
        return store.getBool(pref, default)
    }

    fun cellularMaxAutoHeight(): Int =
        store.getLong(prefKey(PreferenceKeys.CELLULAR_MAX_AUTO_HEIGHT), 720L).toInt()

    fun setEnabled(key: String, enabled: Boolean) {
        val pref = prefKey(key)
        val default = PreferenceKeys.DEFAULTS[key] == true
        val previous = if (store.contains(pref)) store.getBool(pref, default) else default
        store.putBool(pref, enabled)
        if (key == PreferenceKeys.KEYWORD_FILTER_ENABLED) publishKeywordFilter()
        if (previous != enabled) {
            if (key in PreferenceKeys.DEFAULTS) AppLog.event(AppLog.Category.EXTENSION, "preference_changed", mapOf("key" to key, "before" to previous, "after" to enabled))
            bumpVersion()
            notifyChanged(key)
        }
    }

    fun resetToDefault() {
        val changedKeys = mutableListOf<String>()
        if (keywordFilterTerms().isNotEmpty()) changedKeys += PreferenceKeys.KEYWORD_FILTER_TERMS
        store.putString(prefKey(PreferenceKeys.KEYWORD_FILTER_TERMS), "")
        if (hapticStrength() != 30) changedKeys += PreferenceKeys.HAPTIC_STRENGTH
        store.putLong(prefKey(PreferenceKeys.HAPTIC_STRENGTH), 30L)
        if (firstScreen() != MainTab.Home) changedKeys += PreferenceKeys.FIRST_SCREEN
        store.putString(prefKey(PreferenceKeys.FIRST_SCREEN), MainTab.Home.name)
        for ((key, value) in PreferenceKeys.DEFAULTS) {
            val pref = prefKey(key)
            if (!store.contains(pref) || store.getBool(pref, value) != value) {
                changedKeys += key
            }
            store.putBool(pref, value)
        }
        publishKeywordFilter()
        if (changedKeys.isNotEmpty()) {
            AppLog.event(AppLog.Category.EXTENSION, "preferences_reset", mapOf("changed_keys" to changedKeys, "changed_count" to changedKeys.size))
            bumpVersion()
            notifyChanged("*")
        }
    }

    fun allPreferences(): Map<String, Boolean> =
        PreferenceKeys.DEFAULTS.keys.associateWith { isEnabled(it) }

    fun importPreferences(values: Map<String, Boolean>, haptic: Int?, firstScreen: MainTab? = null,
        keywordFilterTerms: List<String>? = null) {
        val changedKeys = mutableListOf<String>()
        keywordFilterTerms?.let { terms ->
            val normalized = normalizeKeywordLines(terms.joinToString("\n"))
            if (normalized != this.keywordFilterTerms()) changedKeys += PreferenceKeys.KEYWORD_FILTER_TERMS
            store.putString(prefKey(PreferenceKeys.KEYWORD_FILTER_TERMS), normalized.joinToString("\n"))
        }
        if (firstScreen != null) {
            if (firstScreen != this.firstScreen()) changedKeys += PreferenceKeys.FIRST_SCREEN
            store.putString(prefKey(PreferenceKeys.FIRST_SCREEN), firstScreen.name)
        }
        if (haptic != null) {
            val next = haptic.coerceIn(0, 100)
            if (next != hapticStrength()) changedKeys += PreferenceKeys.HAPTIC_STRENGTH
            store.putLong(prefKey(PreferenceKeys.HAPTIC_STRENGTH), next.toLong())
        }
        val imported = values.toMutableMap()
        for ((next, previous) in PLAYBACK_MIGRATIONS) {
            if (next !in values) values[previous]?.let { imported[next] = it }
        }
        for ((key, value) in imported) {
            if (key !in PreferenceKeys.DEFAULTS) continue
            val pref = prefKey(key)
            if (!store.contains(pref) || store.getBool(pref, value) != value) {
                changedKeys += key
            }
            store.putBool(pref, value)
        }
        publishKeywordFilter()
        if (changedKeys.isNotEmpty()) {
            AppLog.event(AppLog.Category.EXTENSION, "preferences_imported", mapOf("changed_keys" to changedKeys, "changed_count" to changedKeys.size))
            bumpVersion()
            notifyChanged("*")
        }
    }

    fun hapticStrength(): Int = store.getLong(prefKey(PreferenceKeys.HAPTIC_STRENGTH), 30L).coerceIn(0, 100).toInt()

    fun setHapticStrength(value: Int) {
        val next = value.coerceIn(0, 100)
        if (next == hapticStrength()) return
        val previous = hapticStrength()
        store.putLong(prefKey(PreferenceKeys.HAPTIC_STRENGTH), next.toLong())
        AppLog.event(AppLog.Category.EXTENSION, "preference_changed", mapOf("key" to PreferenceKeys.HAPTIC_STRENGTH, "before" to previous, "after" to next))
        bumpVersion()
        notifyChanged(PreferenceKeys.HAPTIC_STRENGTH)
    }

    /** Persisted appearance; System follows the OS. Applied by [AppAppearance] at startup. */
    fun themeMode(): ThemeMode =
        ThemeMode.entries.getOrElse(
            store.getLong(prefKey(PreferenceKeys.THEME_MODE), 0L).toInt()) { ThemeMode.System }

    fun setThemeMode(mode: ThemeMode) {
        if (mode == themeMode()) return
        val previous = themeMode()
        store.putLong(prefKey(PreferenceKeys.THEME_MODE), mode.ordinal.toLong())
        AppLog.event(AppLog.Category.EXTENSION, "preference_changed",
            mapOf("key" to PreferenceKeys.THEME_MODE, "before" to previous.name, "after" to mode.name))
        bumpVersion()
        notifyChanged(PreferenceKeys.THEME_MODE)
    }

    /** Persisted app language as a BCP-47 tag; empty means "follow the system". */
    fun appLanguage(): String = store.getString(prefKey(PreferenceKeys.APP_LANGUAGE), "")

    fun version(): Long = store.getLong(KEY_VERSION, 0L)

    fun keywordFilterTerms(): List<String> = normalizeKeywordLines(store.getString(prefKey(PreferenceKeys.KEYWORD_FILTER_TERMS), ""))

    fun setKeywordFilterTerms(text: String) {
        val normalized = normalizeKeywordLines(text)
        if (normalized == keywordFilterTerms()) return
        store.putString(prefKey(PreferenceKeys.KEYWORD_FILTER_TERMS), normalized.joinToString("\n"))
        publishKeywordFilter()
        bumpVersion()
        notifyChanged(PreferenceKeys.KEYWORD_FILTER_TERMS)
    }

    private fun publishKeywordFilter() = KeywordFilters.update(
        KeywordFilterRules(isEnabled(PreferenceKeys.KEYWORD_FILTER_ENABLED), keywordFilterTerms()))

    fun firstScreen(): MainTab {
        val name = store.getString(prefKey(PreferenceKeys.FIRST_SCREEN), MainTab.Home.name)
        return MainTab.entries.firstOrNull { it.name == name } ?: MainTab.Home
    }

    fun setFirstScreen(screen: MainTab) {
        if (screen == firstScreen()) return
        val previous = firstScreen()
        store.putString(prefKey(PreferenceKeys.FIRST_SCREEN), screen.name)
        AppLog.event(AppLog.Category.EXTENSION, "preference_changed", mapOf(
            "key" to PreferenceKeys.FIRST_SCREEN, "before" to previous.name, "after" to screen.name))
        bumpVersion()
        notifyChanged(PreferenceKeys.FIRST_SCREEN)
    }

    private fun seedDefaults() {
        migratePlaybackPreferences()
        migrateGestures()
        for ((key, value) in PreferenceKeys.DEFAULTS) {
            val pref = prefKey(key)
            if (!store.contains(pref)) {
                store.putBool(pref, value)
            }
        }
    }

    /** v4 stores defaults as well as choices, so preserve every existing value conservatively. */
    private fun migratePlaybackPreferences() {
        for ((next, previous) in PLAYBACK_MIGRATIONS) {
            if (!store.contains(prefKey(next)) && store.contains(prefKey(previous))) {
                store.putBool(prefKey(next), store.getBool(prefKey(previous), PreferenceKeys.DEFAULTS[previous] == true))
            }
        }
    }

    private fun migrateGestures() {
        if (PreferenceKeys.GESTURE_KEYS.any { store.contains(prefKey(it)) }) return
        val legacy = prefKey(PreferenceKeys.ENABLE_PLAYER_GESTURES)
        val enabled = if (store.contains(legacy)) {
            store.getBool(legacy, true)
        } else {
            true
        }
        for (gesture in PreferenceKeys.GESTURE_KEYS) {
            store.putBool(prefKey(gesture), enabled)
        }
    }

    private fun bumpVersion() {
        store.putLong(KEY_VERSION, version() + 1L)
    }

    private fun prefKey(key: String): String = "$PREFIX$key"

    private companion object {
        val PLAYBACK_MIGRATIONS = mapOf(
            PreferenceKeys.REMEMBER_MUSIC_POSITION to PreferenceKeys.REMEMBER_LAST_POSITION,
            PreferenceKeys.REMEMBER_PODCAST_POSITION to PreferenceKeys.REMEMBER_LAST_POSITION,
            PreferenceKeys.REMEMBER_MUSIC_SPEED to PreferenceKeys.REMEMBER_PLAYBACK_SPEED,
            PreferenceKeys.REMEMBER_PODCAST_SPEED to PreferenceKeys.REMEMBER_PLAYBACK_SPEED,
            PreferenceKeys.REMEMBER_AUDIO_QUALITY to PreferenceKeys.REMEMBER_QUALITY,
        )
        const val TAG = "ExtensionManager"
        const val PREFIX = "preferences:"
        const val KEY_VERSION = "preferences:version"
    }
}
