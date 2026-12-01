package com.hhst.youtubelite.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.hhst.youtubelite.diagnostics.AppLog
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal data class CacheRow(
    val key: String,
    val kind: Int,
    val payload: String,
    val expiresAt: Long,
    val updatedAt: Long,
)

internal data class CacheStats(val count: Int, val payloadBytes: Long)

internal interface CacheEntryStore {
    fun read(key: String): CacheRow?
    fun upsert(row: CacheRow)
    fun delete(key: String)
    fun deleteExpired(nowMs: Long)
    fun stats(): CacheStats
    fun evictableOldest(evictablePrefixes: List<String>, limit: Int): List<Pair<String, Long>>
    fun deleteKeys(keys: List<String>)
    fun isMigrated(marker: String): Boolean
    fun migrateBatch(rows: List<CacheRow>, marker: String)
    fun close() {}
}

internal interface LegacyPrefSource {
    fun keys(): Array<String>
    fun readString(key: String): String?
    fun clearAll()
}

private class PreferenceStoreLegacySource(private val store: PreferenceStore) : LegacyPrefSource {
    override fun keys(): Array<String> = store.keys()
    override fun readString(key: String): String? = store.readString(key)
    override fun clearAll() = store.clearAll()
}

/**
 * Bounded WAL-mode SQLite [JsonCache]: replaces full-file XML rewrites with O(1) indexed row writes,
 * eliminating SharedPreferences write amplification and `QueuedWork.waitToFinish()` stalls.
 */
class SqliteJsonCache internal constructor(
    private val store: CacheEntryStore,
    private val legacy: LegacyPrefSource? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxPayloadBytes: Long = MAX_PAYLOAD_BYTES,
    private val sweepIntervalWrites: Int = SWEEP_INTERVAL_WRITES,
    private val sweepExecutor: Executor = defaultSweepExecutor,
) : JsonCache {

    constructor(
        context: Context,
        dbName: String = DEFAULT_DB_NAME,
        legacyPrefs: PreferenceStore? = null,
    ) : this(
        store = AndroidSqliteCacheStore(context.applicationContext, dbName),
        legacy = legacyPrefs?.let(::PreferenceStoreLegacySource),
    )

    private val migrationLock = Any()
    @Volatile
    private var migrated = false
    private val writeCounter = AtomicInteger(0)
    private val sweepScheduled = AtomicBoolean(false)

    override fun <T : Any> get(key: String, type: Class<T>): T? = getWithExpiry(key, type)?.first

    override fun <T : Any> getWithExpiry(key: String, type: Class<T>): Pair<T, Long?>? {
        ensureMigrated()
        val row = try {
            store.read(key) ?: return null
        } catch (e: Exception) {
            AppLog.event(AppLog.Category.STORAGE, "cache_read_failed",
                mapOf("namespace" to key.substringBefore(':').take(32), "value_type" to type.simpleName), e)
            return null
        }
        val now = clock()
        if (row.expiresAt <= now) {
            AppLog.detail(AppLog.Category.STORAGE, "cache_expired",
                mapOf("namespace" to key.substringBefore(':').take(32)))
            runCatching { store.delete(key) }
            return null
        }
        return try {
            val decoded: T = if (type == String::class.java) {
                if (row.kind != JsonCacheCodec.KIND_STRING) throw IllegalStateException("kind_mismatch")
                @Suppress("UNCHECKED_CAST")
                row.payload as T
            } else {
                if (row.kind != JsonCacheCodec.KIND_OBJECT) throw IllegalStateException("kind_mismatch")
                JsonCacheCodec.decodeObject(row.payload, type)
            }
            decoded to row.expiresAt
        } catch (e: Exception) {
            runCatching { store.delete(key) }
            AppLog.event(AppLog.Category.STORAGE, "cache_corrupt",
                mapOf("namespace" to key.substringBefore(':').take(32), "value_type" to type.simpleName), e)
            null
        }
    }

    override fun put(key: String, value: Any, ttlMs: Long) {
        ensureMigrated()
        val now = clock()
        try {
            val (kind, payload) = if (value is String) {
                JsonCacheCodec.KIND_STRING to value
            } else {
                JsonCacheCodec.KIND_OBJECT to JsonCacheCodec.encodeObject(value)
            }
            store.upsert(CacheRow(key, kind, payload, now + ttlMs, now))
            val writes = writeCounter.incrementAndGet()
            if (sweepIntervalWrites > 0 && writes % sweepIntervalWrites == 0 &&
                sweepScheduled.compareAndSet(false, true)
            ) {
                sweepExecutor.execute {
                    try {
                        sweepNow()
                    } finally {
                        sweepScheduled.set(false)
                    }
                }
            }
        } catch (e: Exception) {
            AppLog.event(AppLog.Category.STORAGE, "cache_write_failed",
                mapOf("namespace" to key.substringBefore(':').take(32), "value_type" to value.javaClass.simpleName),
                e, critical = true)
        }
    }

    override fun invalidate(key: String) {
        ensureMigrated()
        runCatching { store.delete(key) }
    }

    internal fun sweepNow() {
        runCatching {
            store.deleteExpired(clock())
            val stats = store.stats()
            if (stats.count <= maxEntries && stats.payloadBytes <= maxPayloadBytes) return
            val candidates = store.evictableOldest(EVICTABLE_PREFIXES, EVICT_BATCH_LIMIT)
            if (candidates.isEmpty()) return
            var remainingCount = stats.count
            var remainingBytes = stats.payloadBytes
            val toDelete = ArrayList<String>()
            for ((k, bytes) in candidates) {
                if (remainingCount <= maxEntries && remainingBytes <= maxPayloadBytes) break
                toDelete.add(k)
                remainingCount--
                remainingBytes -= bytes
            }
            if (toDelete.isNotEmpty()) {
                store.deleteKeys(toDelete)
            }
        }
    }

    private fun ensureMigrated() {
        if (migrated) return
        synchronized(migrationLock) {
            if (migrated) return
            val source = legacy
            if (source == null) {
                migrated = true
                return
            }
            try {
                if (store.isMigrated(MIGRATION_MARKER)) {
                    migrated = true
                    return
                }
                val now = clock()
                val rows = ArrayList<CacheRow>()
                for (key in source.keys()) {
                    val raw = source.readString(key) ?: continue
                    val parsed = JsonCacheCodec.parseLegacyEntry(raw) ?: continue
                    if (parsed.expiresAt > now) {
                        rows.add(CacheRow(key, parsed.kind, parsed.payload, parsed.expiresAt, now))
                    }
                }
                store.migrateBatch(rows, MIGRATION_MARKER)
                source.clearAll()
                migrated = true
            } catch (e: Exception) {
                // Keep legacy prefs intact if migration fails so user state is never lost.
                AppLog.event(AppLog.Category.STORAGE, "cache_migration_failed", emptyMap(), e, critical = true)
            }
        }
    }

    fun close() = runCatching { store.close() }

    companion object {
        const val DEFAULT_DB_NAME = "media-cache.db"
        const val MAX_ENTRIES = 2_048
        const val MAX_PAYLOAD_BYTES = 16L * 1024L * 1024L
        const val SWEEP_INTERVAL_WRITES = 64
        private const val EVICT_BATCH_LIMIT = 512
        private const val MIGRATION_MARKER = "migrated_from_prefs_v1"

        /** Only rebuildable caches are eligible for LRU eviction; sticky player/queue keys stay intact. */
        internal val EVICTABLE_PREFIXES = listOf("extractor:", "progress:", "artwork:")

        private val defaultSweepExecutor: Executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "media-cache-sweep").apply { isDaemon = true }
        }
    }
}

private class AndroidSqliteCacheStore(
    context: Context,
    dbName: String,
) : SQLiteOpenHelper(context, dbName, null, DB_VERSION), CacheEntryStore {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        runCatching { db.rawQuery("PRAGMA synchronous = NORMAL", null).use { } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS entries (
                k TEXT PRIMARY KEY NOT NULL,
                kind INTEGER NOT NULL,
                v TEXT NOT NULL,
                expires_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_entries_expires ON entries(expires_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_entries_updated ON entries(updated_at)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS meta (
                k TEXT PRIMARY KEY NOT NULL,
                v TEXT NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onCreate(db)

    override fun close() = super<SQLiteOpenHelper>.close()

    override fun read(key: String): CacheRow? {
        readableDatabase.rawQuery(
            "SELECT kind, v, expires_at, updated_at FROM entries WHERE k = ?",
            arrayOf(key),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return CacheRow(
                key = key,
                kind = cursor.getInt(0),
                payload = cursor.getString(1),
                expiresAt = cursor.getLong(2),
                updatedAt = cursor.getLong(3),
            )
        }
    }

    override fun upsert(row: CacheRow) {
        val values = ContentValues(5).apply {
            put("k", row.key)
            put("kind", row.kind)
            put("v", row.payload)
            put("expires_at", row.expiresAt)
            put("updated_at", row.updatedAt)
        }
        writableDatabase.insertWithOnConflict("entries", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun delete(key: String) {
        writableDatabase.delete("entries", "k = ?", arrayOf(key))
    }

    override fun deleteExpired(nowMs: Long) {
        writableDatabase.delete("entries", "expires_at <= ?", arrayOf(nowMs.toString()))
    }

    override fun stats(): CacheStats {
        readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(LENGTH(v)), 0) FROM entries",
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return CacheStats(0, 0L)
            return CacheStats(cursor.getInt(0), cursor.getLong(1))
        }
    }

    override fun evictableOldest(evictablePrefixes: List<String>, limit: Int): List<Pair<String, Long>> {
        if (evictablePrefixes.isEmpty()) return emptyList()
        val where = evictablePrefixes.joinToString(" OR ") { "k LIKE ?" }
        val args = evictablePrefixes.map { "$it%" }.toTypedArray() + limit.toString()
        val result = ArrayList<Pair<String, Long>>()
        readableDatabase.rawQuery(
            "SELECT k, LENGTH(v) FROM entries WHERE $where ORDER BY updated_at ASC LIMIT ?",
            args,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursor.getString(0) to cursor.getLong(1))
            }
        }
        return result
    }

    override fun deleteKeys(keys: List<String>) {
        if (keys.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (chunk in keys.chunked(200)) {
                val placeholders = chunk.joinToString(",") { "?" }
                db.delete("entries", "k IN ($placeholders)", chunk.toTypedArray())
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun isMigrated(marker: String): Boolean {
        readableDatabase.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(marker)).use { cursor ->
            return cursor.moveToFirst()
        }
    }

    override fun migrateBatch(rows: List<CacheRow>, marker: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (row in rows) {
                val values = ContentValues(5).apply {
                    put("k", row.key)
                    put("kind", row.kind)
                    put("v", row.payload)
                    put("expires_at", row.expiresAt)
                    put("updated_at", row.updatedAt)
                }
                db.insertWithOnConflict("entries", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            val meta = ContentValues(2).apply {
                put("k", marker)
                put("v", "1")
            }
            db.insertWithOnConflict("meta", null, meta, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private companion object {
        const val DB_VERSION = 1
    }
}
