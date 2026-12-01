package com.hhst.youtubelite.player.datasource

import com.hhst.youtubelite.extension.PrefStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistedBandwidthStoreTest {
    private class MemoryPrefStore : PrefStore {
        private val map = mutableMapOf<String, Any>()
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun getBool(key: String, default: Boolean): Boolean = (map[key] as? Boolean) ?: default
        override fun putBool(key: String, value: Boolean) { map[key] = value }
        override fun getLong(key: String, default: Long): Long = (map[key] as? Long) ?: default
        override fun putLong(key: String, value: Long) { map[key] = value }
        override fun getString(key: String, default: String): String = (map[key] as? String) ?: default
        override fun putString(key: String, value: String) { map[key] = value }
    }

    @Test fun persistsAndSmoothsWifiAndCellularIndependently() {
        var now = 100_000L
        val store = PersistedBandwidthStore(MemoryPrefStore()) { now }
        assertNull(store.loadWifiEstimate())
        assertNull(store.loadCellularEstimate())

        // Tiny samples are ignored.
        store.record(metered = false, bytesTransferred = 16 * 1024, bitrateEstimate = 8_000_000L)
        assertNull(store.loadWifiEstimate())

        // First valid Wi-Fi sample persists directly.
        store.record(metered = false, bytesTransferred = 128 * 1024, bitrateEstimate = 10_000_000L)
        assertEquals(10_000_000L, store.loadWifiEstimate())

        // Throttled within 30s window.
        now += 5_000L
        store.record(metered = true, bytesTransferred = 128 * 1024, bitrateEstimate = 3_000_000L)
        assertNull(store.loadCellularEstimate())

        // After throttle window, cellular persists separately and Wi-Fi smooths via EMA.
        now += 35_000L
        store.record(metered = true, bytesTransferred = 128 * 1024, bitrateEstimate = 3_000_000L)
        assertEquals(3_000_000L, store.loadCellularEstimate())

        now += 35_000L
        store.record(metered = false, bytesTransferred = 128 * 1024, bitrateEstimate = 20_000_000L)
        assertEquals(16_000_000L, store.loadWifiEstimate())
        assertTrue(store.loadWifiEstimate() != store.loadCellularEstimate())
    }
}
