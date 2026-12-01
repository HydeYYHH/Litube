package com.hhst.youtubelite.extension

import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.downloader.core.DownloadPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordFilterBackupTest {
    private val downloads = object : DownloadPrefs {
        override fun setWifiOnly(value: Boolean) = Unit
        override fun setMaxConnections(value: Int) = Unit
        override fun setDefaultQuality(value: String) = Unit
    }

    @After fun restoreRules() = KeywordFilters.update(KeywordFilterRules())

    @Test fun importAndRestartPreserveWorkingRulesAndResetRestoresUnfilteredContent() {
        val manager = ExtensionManager(MemoryPrefStore())
        manager.setKeywordFilterTerms("Rose\n  ROSE \n\n[a]")
        manager.setEnabled(PreferenceKeys.KEYWORD_FILTER_ENABLED, true)
        val backup = requireNotNull(SettingsBackup.parse(SettingsBackup.export(manager, downloads)))
        val targetStore = MemoryPrefStore()
        val target = ExtensionManager(targetStore)
        SettingsBackup.apply(backup, target, downloads)
        assertTrue(KeywordFilters.blocks("ROSE garden"))
        assertTrue(KeywordFilters.blocks("literal [a]"))
        assertFalse(KeywordFilters.blocks("a"))
        val restarted = ExtensionManager(targetStore)
        assertEquals(listOf("Rose", "[a]"), restarted.keywordFilterTerms())
        assertTrue(KeywordFilters.blocks("rose"))
        restarted.resetToDefault()
        assertFalse(KeywordFilters.blocks("rose"))
        assertTrue(restarted.keywordFilterTerms().isEmpty())
    }

    @Test fun oldBackupsLeaveTermsAloneAndMalformedTermsCannotPartiallyApply() {
        val manager = ExtensionManager(MemoryPrefStore())
        manager.setKeywordFilterTerms("existing")
        manager.setEnabled(PreferenceKeys.KEYWORD_FILTER_ENABLED, true)
        val old = requireNotNull(SettingsBackup.parse("""{"schema":"litube-settings","version":1,"preferences":{}}"""))
        SettingsBackup.apply(old, manager, downloads)
        assertTrue(KeywordFilters.blocks("existing content"))
        assertNull(SettingsBackup.parse("""{"schema":"litube-settings","version":1,"keywordFilterTerms":["new",12]}"""))
        assertTrue(KeywordFilters.blocks("existing content"))
        manager.setEnabled(PreferenceKeys.KEYWORD_FILTER_ENABLED, false)
        assertFalse(KeywordFilters.blocks("existing content"))
        assertEquals(listOf("existing"), manager.keywordFilterTerms())
    }
}
