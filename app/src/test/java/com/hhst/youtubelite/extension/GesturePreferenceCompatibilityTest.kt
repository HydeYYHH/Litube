package com.hhst.youtubelite.extension

import com.hhst.youtubelite.downloader.core.DownloadPrefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GesturePreferenceCompatibilityTest {
    private val miniKeys = listOf(PreferenceKeys.GESTURE_MINI_MOVE_RESIZE, PreferenceKeys.GESTURE_MINI_COLLAPSE)
    private val downloads = object : DownloadPrefs {}

    @Test fun newMiniPreferencesKeepThePreviousExperienceWhileRespectingStoredPlayerChoices() {
        val store = MemoryPrefStore().apply { putBool("preferences:enable_player_gestures", false) }
        val manager = ExtensionManager(store)
        miniKeys.forEach { assertTrue(manager.isEnabled(it)) }
        PreferenceKeys.GESTURE_KEYS.forEach { assertFalse(manager.isEnabled(it)) }
    }

    @Test fun miniChoicesPersistRoundTripAndOldBackupsDoNotResetThem() {
        val store = MemoryPrefStore()
        val manager = ExtensionManager(store)
        miniKeys.forEach { manager.setEnabled(it, false) }
        miniKeys.forEach { assertFalse(ExtensionManager(store).isEnabled(it)) }
        val backup = requireNotNull(SettingsBackup.parse(SettingsBackup.export(manager, downloads)))
        val restored = ExtensionManager(MemoryPrefStore())
        SettingsBackup.apply(backup, restored, downloads)
        miniKeys.forEach { assertFalse(restored.isEnabled(it)) }
        val legacy = requireNotNull(SettingsBackup.parse("""{"schema":"litube-settings","version":1,"preferences":{"enable_pip":false}}"""))
        SettingsBackup.apply(legacy, restored, downloads)
        miniKeys.forEach { assertFalse(restored.isEnabled(it)) }
        restored.resetToDefault()
        miniKeys.forEach { assertTrue(restored.isEnabled(it)) }
    }
}
