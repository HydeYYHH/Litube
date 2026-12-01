package com.hhst.youtubelite.music.domain

import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.player.QueueItem
import java.util.UUID
import kotlinx.serialization.Serializable

import kotlinx.serialization.Transient
@Serializable
enum class MusicKind { SONG, VIDEO, ALBUM, ARTIST, PLAYLIST, PODCAST, EPISODE, GENRE, UNKNOWN }

@Serializable
data class MusicArtist(val title: String, val id: String? = null)

@Serializable
data class MusicMetadata(
    val kind: MusicKind = MusicKind.SONG,
    val artists: List<MusicArtist> = emptyList(),
    val album: MusicArtist? = null,
    val playlistId: String? = null,
    val subtitle: String = "",
)

data class MusicCommand(
    val title: String,
    val key: String,
    val selected: Boolean = false,
    val selectionId: String = key,
)

@Serializable
data class MusicEntry(
    val kind: MusicKind,
    val title: String,
    val videoId: String? = null,
    val browseId: String? = null,
    val playlistId: String? = null,
    val params: String? = null,
    val artists: List<MusicArtist> = emptyList(),
    val album: MusicArtist? = null,
    val artwork: String = "",
    val subtitle: String = "",
    val durationSeconds: Long? = null,
    val available: Boolean = true,
    val explicit: Boolean = false,
    val entryId: String? = null,
    @Transient val commands: List<MusicCommand> = emptyList(),
    val musicContext: Boolean = true,
    @Transient val historyRemovalKey: String? = null,
) {
    val key get() = videoId ?: browseId ?: playlistId ?: "$kind:$title"
    fun queueItem(occurrence: String = entryId ?: UUID.randomUUID().toString()): QueueItem? = videoId?.let {
        QueueItem(
            it,
            title = title,
            author = artists.joinToString(", ") { artist -> artist.title }.takeIf { joined -> joined.isNotBlank() },
            thumbnailUrl = artwork.takeIf { url -> url.isNotBlank() },
            entryId = occurrence,
            music = MusicMetadata(kind, artists, album, playlistId, subtitle).takeIf { musicContext },
        )
    }
}

fun MusicEntry.isBlocked(rules: KeywordFilterRules = KeywordFilters.state.value.rules): Boolean =
    rules.blocks(title, subtitle, artists.joinToString(", ") { it.title })

data class MusicSection(val title: String, val entries: List<MusicEntry>, val next: String? = null,
    val more: MusicRequest? = null)

@Serializable
data class MusicSectionSnapshot(val title: String, val entries: List<MusicEntry>)

@Serializable
data class MusicTabSnapshot(val title: String = "", val subtitle: String = "", val sections: List<MusicSectionSnapshot> = emptyList())

data class MusicRequest(val browseId: String = "FEmusic_home", val params: String? = null,
    val library: String? = null)

data class MusicPage(val title: String = "", val subtitle: String = "", val description: String = "",
    val artwork: String = "", val sections: List<MusicSection> = emptyList(),
    val next: String? = null, val filters: List<MusicCommand> = emptyList(),
    val commands: List<MusicCommand> = emptyList(), val messages: List<String> = emptyList(),
    val primaryShelfIndex: Int? = null, val headerArtists: List<MusicArtist> = emptyList()) {
    val entries get() = sections.flatMap { it.entries }

    fun append(sectionIndex: Int?, continuation: MusicPage): MusicPage {
        val target = sectionIndex ?: primaryShelfIndex
        val oldCursor = if (sectionIndex == null) next else sections.getOrNull(sectionIndex)?.next
        val following = continuation.next?.takeUnless { it == oldCursor }
        if (target == null) return copy(
            sections = sections + continuation.sections,
            next = following,
            primaryShelfIndex = continuation.primaryShelfIndex?.let { sections.size + it },
        )
        val updated = sections.mapIndexed { index, section ->
            if (index == target) section.copy(entries = section.entries + continuation.entries,
                next = if (sectionIndex == null) null else following) else section
        }
        return copy(sections = updated, next = if (sectionIndex == null) following else next)
    }
}

data class MusicTrack(val key: String, val items: List<QueueItem>, val alternatives: List<MusicEntry>, val next: String?)
data class LyricLine(val text: String, val startMs: Long, val endMs: Long?)
data class MusicLyrics(val text: String, val source: String?, val lines: List<LyricLine> = emptyList())

interface MusicRepository {
    suspend fun page(request: MusicRequest): MusicPage
    suspend fun next(cursor: String): MusicPage
    suspend fun filter(key: String): MusicPage
    suspend fun search(query: String, kind: MusicKind? = null): MusicPage
    suspend fun suggestions(query: String): List<String>
    suspend fun track(videoId: String, playlistId: String? = null): MusicTrack
    suspend fun radio(videoId: String): MusicTrack
    suspend fun nextQueue(cursor: String): MusicTrack
    suspend fun lyrics(track: String): MusicLyrics
    suspend fun related(track: String): MusicPage
    suspend fun perform(key: String)
}
