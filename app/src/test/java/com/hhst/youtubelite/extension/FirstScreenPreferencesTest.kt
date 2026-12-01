package com.hhst.youtubelite.extension

import com.hhst.youtubelite.downloader.core.DownloadPrefs
import com.hhst.youtubelite.ui.components.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstScreenPreferencesTest {
    private val downloads = object : DownloadPrefs {}

    @Test fun absentOrUnknownStoredScreenUsesHome() {
        val store = MemoryPrefStore()
        assertEquals(MainTab.Home, ExtensionManager(store).firstScreen())
        store.putString("preferences:first_screen", "RemovedDestination")
        assertEquals(MainTab.Home, ExtensionManager(store).firstScreen())
    }

    @Test fun selectionPersistsAcrossManagersAndOnlyChangesNotify() {
        val store = MemoryPrefStore()
        val manager = ExtensionManager(store)
        val changes = mutableListOf<String>()
        manager.addOnChangedListener { changes += it }
        val version = manager.version()
        manager.setFirstScreen(MainTab.You)
        manager.setFirstScreen(MainTab.You)
        assertEquals(MainTab.You, ExtensionManager(store).firstScreen())
        assertEquals(listOf(PreferenceKeys.FIRST_SCREEN), changes)
        assertEquals(version + 1, manager.version())
        manager.resetToDefault()
        assertEquals(MainTab.Home, manager.firstScreen())
        assertEquals(listOf(PreferenceKeys.FIRST_SCREEN, "*"), changes)
    }

    @Test fun everyScreenRoundTripsAndLegacyBackupsPreserveTheCurrentSelection() {
        val manager = ExtensionManager(MemoryPrefStore())
        for (screen in MainTab.entries) {
            manager.setFirstScreen(screen)
            val exported = SettingsBackup.export(manager, downloads)
            val target = ExtensionManager(MemoryPrefStore())
            SettingsBackup.apply(requireNotNull(SettingsBackup.parse(exported)), target, downloads)
            assertEquals(screen, target.firstScreen())
        }
        manager.setFirstScreen(MainTab.Shorts)
        val legacy = requireNotNull(SettingsBackup.parse(
            """{"schema":"litube-settings","version":1,"preferences":{"enable_pip":false}}"""))
        SettingsBackup.apply(legacy, manager, downloads)
        assertEquals(MainTab.Shorts, manager.firstScreen())
        assertEquals(false, manager.isEnabled(PreferenceKeys.ENABLE_PIP))
    }

    @Test fun malformedScreenCannotPartiallyApplyOtherPreferences() {
        listOf("\"RemovedDestination\"", "1", "true", "[]", "{}").forEach { value ->
            assertNull(SettingsBackup.parse(
                """{"schema":"litube-settings","version":1,"firstScreen":$value}"""))
        }
        val manager = ExtensionManager(MemoryPrefStore())
        manager.setFirstScreen(MainTab.You)
        val version = manager.version()
        val failure = runCatching {
            SettingsBackup.apply(SettingsBackupData(schema = SettingsBackup.SCHEMA,
                preferences = mapOf(PreferenceKeys.ENABLE_PIP to false), firstScreen = "RemovedDestination"),
                manager, downloads)
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals(MainTab.You, manager.firstScreen())
        assertTrue(manager.isEnabled(PreferenceKeys.ENABLE_PIP))
        assertEquals(version, manager.version())
    }
}
