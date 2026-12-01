package com.hhst.youtubelite.player

import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.core.JsonCache
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.music.domain.MusicMetadata
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull

/** Stable queue owner (device or one signed-in account plus delegated channel); derived from stable identity fields so a stored queue survives restarts and cookie renewal under the same owner. */
@ConsistentCopyVisibility
data class QueueOwner private constructor(val id: String) {
    companion object {
        /** Every signed-out state, including the whole-app anonymous switch. */
        val DEVICE = QueueOwner("device")

        fun account(accountId: String, onBehalfOfUser: String? = null): QueueOwner = QueueOwner(
            if (onBehalfOfUser.isNullOrBlank()) "a:$accountId" else "a:$accountId:c:$onBehalfOfUser",
        )

        fun from(signedIn: Boolean, accountId: String?, onBehalfOfUser: String?): QueueOwner =
            if (signedIn && !accountId.isNullOrBlank()) account(accountId, onBehalfOfUser) else DEVICE
    }
}

@Serializable
enum class QueueOrigin { MANUAL, SOURCE, RECOMMENDATION }

@Serializable
data class QueueItem(
    val videoId: String = "",
    val url: String = "",
    val title: String = "",
    val author: String? = null,
    val thumbnailUrl: String? = null,
    val entryId: String = videoId,
    val music: MusicMetadata? = null,
    val origin: QueueOrigin = QueueOrigin.MANUAL,
) {
    val recommended: Boolean get() = origin == QueueOrigin.RECOMMENDATION

    fun isBlocked(rules: KeywordFilterRules = KeywordFilters.state.value.rules): Boolean =
        rules.blocks(title, author, music?.subtitle, music?.album?.title)
}

data class QueueState(
    val enabled: Boolean = false,
    val items: List<QueueItem> = emptyList(),
    val owner: QueueOwner = QueueOwner.DEVICE,
    val currentEntryId: String? = null,
)

/** Queue persistence + navigation. Backed by [JsonCache] with a long (but finite) TTL — `Long.MAX_VALUE` would overflow `now + ttl` and expire immediately. Storage is partitioned by [QueueOwner]; mutators take an owner token captured before async work and a stale token drops the write so it can never land in the newly active queue. */
class QueueRepository(
    private val cache: JsonCache,
    private val ownerProvider: () -> QueueOwner = { QueueOwner.DEVICE },
) {
    @Serializable
    private data class ProgramCheckpoint(
        val enabled: Boolean,
        val items: List<QueueItem>,
        val currentEntryId: String?,
    )

    private val lock = Any()
    private var active: QueueOwner = ownerProvider()
    private var playingVideoId: String? = null
    private var manualQueue: QueueState? = null
    private val _state = MutableStateFlow(loadActiveQueue(active))
    private val visibleState = MutableStateFlow(visible(_state.value))
    val state: StateFlow<QueueState> = visibleState.asStateFlow()

    private fun visible(state: QueueState): QueueState = state.copy(
        items = state.items.filterNot { it.isBlocked() })

    /** Filtering changes the visible queue, never the persisted user collection. */
    fun refreshKeywordFilters() = synchronized(lock) { visibleState.value = visible(_state.value) }

    fun currentOwner(): QueueOwner = synchronized(lock) { active }

    fun hasProgram(): Boolean = synchronized(lock) { manualQueue != null }

    /** Activates the current owner's stored queue; same-owner activation is a no-op so cookie renewal does not reload. */
    fun activate() {
        val owner = ownerProvider()
        synchronized(lock) {
            if (owner == active) return
            active = owner
            _state.value = loadActiveQueue(owner)
            visibleState.value = visible(_state.value)
            AppLog.event(AppLog.Category.PLAYER, "queue_owner_activated",
                mapOf("owner" to owner.id, "item_count" to _state.value.items.size))
        }
    }

    fun setEnabled(enabled: Boolean, owner: QueueOwner? = null) {
        guarded(owner) {
            _state.update { it.copy(enabled = enabled) }
            val manual = manualQueue
            if (manual != null && manual.enabled != enabled) {
                val updated = manual.copy(enabled = enabled)
                manualQueue = updated
                save(updated)
            }
            save()
        }
    }

    fun add(item: QueueItem, owner: QueueOwner? = null) {
        val clean = sanitize(item)?.let {
            it.copy(title = it.title.ifBlank { it.videoId })
        } ?: return
        guarded(owner) {
            _state.update { s ->
                val existing = s.items.firstOrNull { it.entryId == clean.entryId }
                when {
                    existing == null -> s.copy(items = evictOverflow(s.items + clean, keepVideoId = playingVideoId))
                    existing.origin != QueueOrigin.MANUAL && clean.origin == QueueOrigin.MANUAL ->
                        s.copy(items = s.items.map { if (it.entryId == existing.entryId) clean else it })
                    else -> s
                }
            }
            persistProgramManualItems(enable = true)
            save()
        }
    }

    fun addAll(items: List<QueueItem>, owner: QueueOwner? = null) {
        val cleanItems = items.mapNotNull { raw ->
            sanitize(raw)?.let { it.copy(title = it.title.ifBlank { it.videoId }) }
        }
        if (cleanItems.isEmpty()) return
        guarded(owner) {
            _state.update { s ->
                var current = s.items
                for (clean in cleanItems) {
                    val existing = current.firstOrNull { it.entryId == clean.entryId }
                    current = when {
                        existing == null -> evictOverflow(current + clean, keepVideoId = playingVideoId)
                        existing.origin != QueueOrigin.MANUAL && clean.origin == QueueOrigin.MANUAL ->
                            current.map { if (it.entryId == existing.entryId) clean else it }
                        else -> current
                    }
                }
                s.copy(enabled = true, items = current)
            }
            persistProgramManualItems(enable = true)
            save()
        }
    }

    /** "Play next": insert after the playing entry (or move it there); the playing item itself is never moved, and with no playing entry the target lands at the head where [nextStrict] resumes an unknown current. */
    fun addNext(item: QueueItem, owner: QueueOwner? = null) {
        val clean = sanitize(item)?.let {
            it.copy(title = it.title.ifBlank { it.videoId })
        } ?: return
        guarded(owner) {
            val playing = playingVideoId
            if (state.value.currentEntryId == clean.entryId) return@guarded
            _state.update { s ->
                val without = s.items.filterNot { it.entryId == clean.entryId }
                val after = without.indexOfFirst { it.entryId == state.value.currentEntryId || state.value.currentEntryId == null && it.videoId == playing }
                val at = if (after >= 0) after + 1 else 0
                val items = without.toMutableList().apply { add(at.coerceAtMost(size), clean) }
                // Insert-after-current orders targets newest-first, so overflow must drop from the tail — head-first eviction would evict the target the user just chose.
                s.copy(items = evictOverflow(items, keepVideoId = playingVideoId, dropFromHead = false))
            }
            persistProgramManualItems(enable = true)
            save()
        }
    }

    fun remove(videoId: String, owner: QueueOwner? = null) {
        guarded(owner) {
            _state.update { s ->
                s.copy(
                    items = s.items.filterNot { it.entryId == videoId },
                    currentEntryId = s.currentEntryId?.takeUnless { it == videoId },
                )
            }
            persistProgramManualItems()
            save()
        }
    }

    fun clear(owner: QueueOwner? = null) {
        guarded(owner) {
            _state.update { it.copy(items = emptyList(), currentEntryId = null) }
            persistProgramManualItems()
            save()
        }
    }

    fun clearRecommendations(owner: QueueOwner? = null) {
        guarded(owner) {
            _state.update { s ->
                s.copy(items = s.items.filter { it.origin != QueueOrigin.RECOMMENDATION || it.entryId == s.currentEntryId })
            }
            persistProgramManualItems()
            save()
        }
    }

    fun move(fromIndex: Int, toIndex: Int, owner: QueueOwner? = null) {
        guarded(owner) {
            val displayed = visibleState.value.items
            val from = displayed.getOrNull(fromIndex)?.entryId ?: return@guarded
            val to = displayed.getOrNull(toIndex)?.entryId ?: return@guarded
            if (from == to) return@guarded
            _state.update { s ->
                val items = s.items.toMutableList()
                val at = items.indexOfFirst { it.entryId == from }
                if (at < 0) return@update s
                val moving = items.removeAt(at)
                val target = items.indexOfFirst { it.entryId == to }
                if (target < 0) return@update s
                val promoted = if (moving.origin == QueueOrigin.RECOMMENDATION &&
                    items[target].origin != QueueOrigin.RECOMMENDATION
                ) {
                    moving.copy(origin = QueueOrigin.MANUAL)
                } else {
                    moving
                }
                items.add(target + if (toIndex > fromIndex) 1 else 0, promoted)
                s.copy(items = items)
            }
            persistProgramManualItems()
            save()
        }
    }

    fun upsertPlaying(item: QueueItem, owner: QueueOwner? = null) {
        val clean = sanitize(item) ?: return
        guarded(owner) {
            playingVideoId = clean.videoId
            _state.update { s ->
                val items = s.items.toMutableList()
                val existing = items.indexOfFirst { it.entryId == s.currentEntryId && it.videoId == clean.videoId }
                    .takeIf { it >= 0 } ?: items.indexOfFirst { it.entryId == clean.entryId }
                if (existing >= 0) {
                    val old = items[existing]
                    items[existing] = old.copy(
                        url = clean.url,
                        title = clean.title.ifBlank { old.title },
                        author = clean.author ?: old.author,
                        thumbnailUrl = old.thumbnailUrl?.takeIf { old.music != null } ?: clean.thumbnailUrl,
                        music = clean.music ?: old.music,
                    )
                } else {
                    items += clean
                }
                s.copy(items = evictOverflow(items, keepVideoId = clean.videoId),
                    currentEntryId = items[existing.takeIf { it >= 0 } ?: items.lastIndex].entryId)
            }
            save()
        }
    }

    fun select(entryId: String): QueueItem? = synchronized(lock) {
        val item = state.value.items.firstOrNull { it.entryId == entryId } ?: return@synchronized null
        playingVideoId = item.videoId
        _state.update { it.copy(currentEntryId = entryId) }
        visibleState.value = visible(_state.value)
        save()
        item
    }

    fun replaceCurrent(item: QueueItem): QueueItem? = synchronized(lock) {
        val current = state.value.currentEntryId ?: return@synchronized null
        val existing = _state.value.items.firstOrNull { it.entryId == current } ?: return@synchronized null
        val clean = sanitize(item.copy(entryId = current, origin = existing.origin)) ?: return@synchronized null
        _state.update { it.copy(items = it.items.map { old -> if (old.entryId == current) clean else old }) }
        visibleState.value = visible(_state.value)
        persistProgramManualItems()
        save()
        clean
    }

    fun replace(items: List<QueueItem>, owner: QueueOwner? = null) = guarded(owner) {
        val clean = items.mapNotNull(::sanitize).distinctBy { it.entryId }.take(MAX_ITEMS)
        _state.update { it.copy(enabled = true, items = clean, currentEntryId = null) }
        save()
    }

    fun startProgram(items: List<QueueItem>, startEntryId: String): QueueItem? = synchronized(lock) {
        val source = items.mapNotNull(::sanitize).distinctBy { it.entryId }
        val chosen = source.firstOrNull { it.entryId == startEntryId } ?: return@synchronized null
        val previous = _state.value
        val manualItems = previous.items.filter { it.origin == QueueOrigin.MANUAL }
        if (manualQueue == null) {
            manualQueue = previous.copy(
                items = manualItems,
                currentEntryId = previous.currentEntryId?.takeIf { id -> manualItems.any { it.entryId == id } },
            )
        }
        val at = previous.items.indexOfFirst { it.entryId == previous.currentEntryId }
        val chosenKey = chosen.videoId to chosen.music?.kind
        val sameAsChosen: (QueueItem) -> Boolean = {
            it.entryId == startEntryId || (it.videoId to it.music?.kind) == chosenKey
        }
        val preceding = previous.items.take(at + 1).filter { it.origin == QueueOrigin.MANUAL && !sameAsChosen(it) }
        val prefix = preceding.mapTo(hashSetOf()) { it.entryId }
        val following = manualItems.filter { it.entryId !in prefix && !sameAsChosen(it) }
        val selected = chosen.copy(origin = if (manualItems.any(sameAsChosen)) QueueOrigin.MANUAL else QueueOrigin.SOURCE)
        // A playlist can intentionally repeat its playing media with a different entry ID.
        val keptKeys = (preceding + following).mapTo(hashSetOf()) { it.videoId to it.music?.kind }
        val remainingSource = source
            .filterNot { it.entryId == startEntryId || (it.videoId to it.music?.kind) in keptKeys }
            .map { it.copy(origin = QueueOrigin.SOURCE) }
        val order = (preceding + selected + following + remainingSource).distinctBy { it.entryId }
        val limit = maxOf(MAX_ITEMS, manualItems.size + 1)
        playingVideoId = selected.videoId
        _state.value = previous.copy(enabled = true, items = order.take(limit), currentEntryId = selected.entryId)
        visibleState.value = visible(_state.value)
        save()
        selected
    }

    fun endProgram() = synchronized(lock) {
        val manual = manualQueue ?: return@synchronized
        cache.invalidate(programKey(active))
        manualQueue = null
        playingVideoId = manual.items.firstOrNull { it.entryId == manual.currentEntryId }?.videoId
        _state.value = manual
        visibleState.value = visible(manual)
    }

    fun append(items: List<QueueItem>, owner: QueueOwner? = null) = guarded(owner) {
        val clean = items.mapNotNull(::sanitize)
        _state.update { it.copy(items = evictOverflow((it.items + clean).distinctBy { item -> item.entryId }, playingVideoId)) }
        save()
    }

    fun appendRecommendations(items: List<QueueItem>, owner: QueueOwner) = guarded(owner) {
        if (items.isEmpty()) return@guarded
        if (manualQueue == null) manualQueue = _state.value
        append(items.map { it.copy(origin = QueueOrigin.RECOMMENDATION) }, owner)
    }

    private fun currentIndex(items: List<QueueItem>, videoId: String?): Int {
        val selected = state.value.currentEntryId
        return items.indexOfFirst { it.entryId == selected && it.videoId == videoId }
            .takeIf { it >= 0 } ?: items.indexOfFirst { it.videoId == videoId }
    }

    private fun evictOverflow(items: List<QueueItem>, keepVideoId: String?, dropFromHead: Boolean = true): List<QueueItem> {
        val limit = if (manualQueue != null) maxOf(MAX_ITEMS, items.count { it.origin == QueueOrigin.MANUAL } + 1)
        else if (items.any { it.music != null }) MAX_ITEMS else 50
        if (items.size <= limit) return items
        val kept = items.toMutableList()
        val current = state.value.currentEntryId
        while (kept.size > limit) {
            fun droppable(item: QueueItem) = if (current != null) item.entryId != current else item.videoId != keepVideoId
            val generated = if (manualQueue != null) kept.indexOfLast { it.origin != QueueOrigin.MANUAL && droppable(it) } else -1
            val drop = generated.takeIf { it >= 0 }
                ?: if (dropFromHead) kept.indexOfFirst(::droppable) else kept.indexOfLast(::droppable)
            if (drop < 0) break
            kept.removeAt(drop)
        }
        return kept
    }

    /** Without wrapping: null at the tail and when the current video is not queued; navigation stops at the tail — there is no whole-queue loop mode. */
    fun nextStrict(currentVideoId: String?): QueueItem? {
        val items = state.value.items
        if (items.isEmpty()) return null
        val idx = currentIndex(items, currentVideoId)
        if (idx < 0) return items.first()
        return items.getOrNull(idx + 1)
    }

    fun previous(currentVideoId: String?): QueueItem? {
        val items = state.value.items
        val idx = currentIndex(items, currentVideoId)
        return if (idx > 0) items[idx - 1] else null
    }

    fun random(currentVideoId: String?): QueueItem? {
        val candidates = state.value.items.filterIndexed { index, _ -> index != currentIndex(state.value.items, currentVideoId) }
        return candidates.randomOrNull()
    }

    private fun <T> guarded(owner: QueueOwner?, block: () -> T): T? = synchronized(lock) {
        if (owner != null && owner != active) {
            AppLog.event(AppLog.Category.PLAYER, "queue_write_dropped",
                mapOf("requested" to owner.id, "active" to active.id))
            return null
        }
        block().also { visibleState.value = visible(_state.value) }
    }

    private fun loadState(owner: QueueOwner): QueueState {
        var itemsJson = cache.get(itemsKey(owner), String::class.java)
        var enabledStr = cache.get(enabledKey(owner), String::class.java)
        // One-time fallback: the pre-identity global queue belongs to this device, never to account owners; stops once the first per-owner save writes both keys.
        if (owner == QueueOwner.DEVICE) {
            if (itemsJson == null) itemsJson = cache.get(LEGACY_ITEMS, String::class.java)
            if (enabledStr == null) enabledStr = cache.get(LEGACY_ENABLED, String::class.java)
        }
        val enabled = enabledStr?.toBooleanStrictOrNull() == true
        val items = if (itemsJson == null) {
            emptyList()
        } else {
            runCatching {
                // Previous parser tolerated nulls: they decode as nulls (dropped below) or coerce to defaults; any other malformed row still fails the read.
                val json = Json {
                    ignoreUnknownKeys = true; coerceInputValues = true }
                val array = json.parseToJsonElement(itemsJson)
                    as JsonArray
                array.map { if (it is JsonNull) null
                    else json.decodeFromJsonElement(QueueItem.serializer(), it) }
            }.onFailure { AppLog.event(AppLog.Category.STORAGE, "queue_cache_corrupt", failure = it) }.getOrNull().orEmpty()
                .mapNotNull { raw -> raw?.let(::sanitize) }
                .distinctBy { it.entryId }
                .map { it.copy(title = it.title.ifBlank { it.videoId }) }
                .takeLast(MAX_ITEMS)
        }
        return QueueState(enabled = enabled, items = items, owner = owner,
            currentEntryId = cache.get("queue:entry:${owner.id}", String::class.java)?.takeIf { id -> items.any { it.entryId == id } })
    }

    private fun loadActiveQueue(owner: QueueOwner): QueueState {
        val manual = loadState(owner)
        val program = loadProgram(owner)
        manualQueue = manual.takeIf { program != null }
        val queue = program ?: manual
        playingVideoId = queue.items.firstOrNull { it.entryId == queue.currentEntryId }?.videoId
            ?: cache.get(playingKey(owner), String::class.java).takeIf { program == null }
        return queue
    }

    private fun loadProgram(owner: QueueOwner): QueueState? {
        val json = cache.get(programKey(owner), String::class.java) ?: return null
        val saved = runCatching { Json.decodeFromString(ProgramCheckpoint.serializer(), json) }
            .onFailure { AppLog.event(AppLog.Category.STORAGE, "queue_program_cache_corrupt", failure = it) }
            .getOrNull() ?: return null
        val items = saved.items.mapNotNull(::sanitize).distinctBy { it.entryId }.take(MAX_ITEMS + 1)
        return QueueState(
            enabled = saved.enabled,
            items = items,
            owner = owner,
            currentEntryId = saved.currentEntryId?.takeIf { id -> items.any { it.entryId == id } },
        )
    }

    /** Page JS and persisted cache are untrusted: keep a real video id, canonical watch URL, bounded text, and an allowed thumbnail host. */
    private fun sanitize(item: QueueItem): QueueItem? {
        val id = VideoId.parse(item.url) ?: VideoId.parse(item.videoId)
            ?: return null
        return QueueItem(
            videoId = id,
            url = VideoId.watchUrl(id),
            title = item.title.orEmpty().trim().take(MAX_TITLE),
            author = item.author?.trim()?.take(MAX_AUTHOR)?.ifEmpty { null },
            thumbnailUrl = item.thumbnailUrl?.takeIf { item.music != null &&
                (it.startsWith("https://lh3.googleusercontent.com/") || it.startsWith("https://yt3.googleusercontent.com/") || it.startsWith("https://i.ytimg.com/") || it.startsWith("https://yt3.ggpht.com/")) } ?: VideoId.thumbnailUrl(id),
            entryId = item.entryId.trim().take(200).ifBlank { id },
            music = item.music,
            origin = item.origin,
        )
    }

    private fun save() {
        val state = _state.value
        if (manualQueue == null) {
            save(state)
        } else {
            val checkpoint = ProgramCheckpoint(state.enabled, state.items, state.currentEntryId)
            cache.put(programKey(active), Json.encodeToString(ProgramCheckpoint.serializer(), checkpoint), TTL_MS)
        }
    }

    private fun persistProgramManualItems(enable: Boolean = false) {
        val manual = manualQueue ?: return
        val items = _state.value.items.filter { it.origin == QueueOrigin.MANUAL }
        val updated = manual.copy(
            items = items,
            enabled = manual.enabled || enable,
            currentEntryId = manual.currentEntryId?.takeIf { selected -> items.any { it.entryId == selected } },
        )
        manualQueue = updated
        if (updated != manual) save(updated)
    }

    private fun save(s: QueueState) {
        AppLog.event(AppLog.Category.PLAYER, "queue_changed",
            mapOf("owner" to active.id, "enabled" to s.enabled, "item_count" to s.items.size))
        cache.put(itemsKey(active), Json.encodeToString(
            ListSerializer(QueueItem.serializer()), s.items), TTL_MS)
        cache.put(enabledKey(active), s.enabled.toString(), TTL_MS)
        val entryKey = "queue:entry:${active.id}"
        s.currentEntryId?.let { cache.put(entryKey, it, TTL_MS) } ?: cache.invalidate(entryKey)
        s.items.firstOrNull { it.entryId == s.currentEntryId }?.videoId
            ?.let { cache.put(playingKey(active), it, TTL_MS) }
            ?: cache.invalidate(playingKey(active))
    }

    private fun itemsKey(owner: QueueOwner) = "queue:items:${owner.id}"
    private fun enabledKey(owner: QueueOwner) = "queue:enabled:${owner.id}"
    private fun playingKey(owner: QueueOwner) = "queue:playing:${owner.id}"
    private fun programKey(owner: QueueOwner) = "queue:program:${owner.id}"

    companion object {
        /** Pre-identity global keys, read once as the device owner's fallback. */
        private const val LEGACY_ITEMS = "queue:items"
        private const val LEGACY_ENABLED = "queue:enabled"
        private const val MAX_ITEMS = 1000
        private const val MAX_TITLE = 200
        private const val MAX_AUTHOR = 100
        private val TTL_MS = TimeUnit.DAYS.toMillis(365)
    }
}
