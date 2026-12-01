package com.hhst.youtubelite.core

import com.hhst.youtubelite.player.engine.ResumePoint
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SqliteJsonCacheTest {

    private class InMemoryCacheEntryStore : CacheEntryStore {
        val rows = LinkedHashMap<String, CacheRow>()
        val markers = HashSet<String>()
        var failMigration = false

        override fun read(key: String): CacheRow? = rows[key]
        override fun upsert(row: CacheRow) { rows[row.key] = row }
        override fun delete(key: String) { rows.remove(key) }
        override fun deleteExpired(nowMs: Long) {
            rows.entries.removeIf { it.value.expiresAt <= nowMs }
        }
        override fun stats(): CacheStats = CacheStats(
            rows.size,
            rows.values.sumOf { it.payload.length.toLong() },
        )
        override fun evictableOldest(evictablePrefixes: List<String>, limit: Int): List<Pair<String, Long>> =
            rows.values
                .filter { row -> evictablePrefixes.any { row.key.startsWith(it) } }
                .sortedBy { it.updatedAt }
                .take(limit)
                .map { it.key to it.payload.length.toLong() }
        override fun deleteKeys(keys: List<String>) { keys.forEach(rows::remove) }
        override fun isMigrated(marker: String): Boolean = marker in markers
        override fun migrateBatch(rows: List<CacheRow>, marker: String) {
            if (failMigration) error("simulated db error")
            rows.forEach { this.rows[it.key] = it }
            markers.add(marker)
        }
    }

    private class FakeLegacyPrefs(initial: Map<String, String>) : LegacyPrefSource {
        val map = LinkedHashMap(initial)
        var cleared = false
        override fun keys(): Array<String> = map.keys.toTypedArray()
        override fun readString(key: String): String? = map[key]
        override fun clearAll() {
            cleared = true
            map.clear()
        }
    }

    private val directExecutor = Executor { it.run() }

    @Test fun roundTripsStringsAndObjectsAndDeletesExpiredAndCorruptEntries() {
        var now = 1_000L
        val store = InMemoryCacheEntryStore()
        val cache = SqliteJsonCache(store, clock = { now }, sweepExecutor = directExecutor)

        cache.put("player:quality", "1080p", 60_000L)
        cache.put("progress:v1", ResumePoint(42_500L), 10_000L)

        assertEquals("1080p", cache.get("player:quality", String::class.java))
        assertEquals(ResumePoint(42_500L) to 11_000L, cache.getWithExpiry("progress:v1", ResumePoint::class.java))

        store.rows["progress:bad"] = CacheRow("progress:bad", JsonCacheCodec.KIND_OBJECT, "{not-json", 99_999L, now)
        assertNull(cache.get("progress:bad", ResumePoint::class.java))
        assertFalse(store.rows.containsKey("progress:bad"))

        now = 12_000L
        assertNull(cache.get("progress:v1", ResumePoint::class.java))
        assertFalse(store.rows.containsKey("progress:v1"))
        assertEquals("1080p", cache.get("player:quality", String::class.java))
    }

    @Test fun boundedEvictionRemovesOldestRebuildableEntriesWhilePreservingStickyPrefs() {
        var now = 1_000L
        val store = InMemoryCacheEntryStore()
        val cache = SqliteJsonCache(
            store = store,
            clock = { now },
            maxEntries = 3,
            maxPayloadBytes = 1024L * 1024L,
            sweepIntervalWrites = 1,
            sweepExecutor = directExecutor,
        )

        cache.put("player:quality", "1080p", 100_000L)
        now += 10
        cache.put("queue:default", "qdata", 100_000L)
        now += 10
        cache.put("extractor:metadata:old", "m1", 100_000L)
        now += 10
        cache.put("progress:newer", ResumePoint(5_000L), 100_000L)

        // Cap 3: oldest evictable ("extractor:metadata:old") goes; sticky player/queue keys remain.
        assertEquals(3, store.rows.size)
        assertNull(cache.get("extractor:metadata:old", String::class.java))
        assertEquals("1080p", cache.get("player:quality", String::class.java))
        assertEquals("qdata", cache.get("queue:default", String::class.java))
        assertEquals(ResumePoint(5_000L), cache.get("progress:newer", ResumePoint::class.java))
    }

    @Test fun oneTimeMigrationCopiesValidLegacyEntriesAndClearsOldStoreAtomically() {
        var now = 5_000L
        val resumeJson = JsonCacheCodec.encodeObject(ResumePoint(12_345L))
        val legacy = FakeLegacyPrefs(
            mapOf(
                "player:quality" to """{"until":50000,"str":"720p"}""",
                "progress:abc" to """{"until":60000,"obj":$resumeJson}""",
                "progress:expired" to """{"until":4000,"obj":$resumeJson}""",
                "broken" to "not-json",
            ),
        )
        val store = InMemoryCacheEntryStore().apply { failMigration = true }
        val cache = SqliteJsonCache(store, legacy = legacy, clock = { now }, sweepExecutor = directExecutor)

        assertNull(cache.get("player:quality", String::class.java))
        assertFalse(legacy.cleared)

        store.failMigration = false
        assertEquals("720p", cache.get("player:quality", String::class.java))
        assertEquals(ResumePoint(12_345L), cache.get("progress:abc", ResumePoint::class.java))
        assertNull(cache.get("progress:expired", ResumePoint::class.java))
        assertTrue(legacy.cleared)
        assertTrue(legacy.map.isEmpty())
    }
}
