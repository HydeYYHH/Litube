package com.hhst.youtubelite.search.domain

import com.hhst.youtubelite.music.domain.MusicEntry
import java.util.Locale

internal object SearchRelevance {
    private val irrelevantShelfMarkers = listOf(
        "people also watched",
        "others also watched",
        "for you",
        "previously watched",
        "watch again",
        "continue watching",
        "channels new to you",
        "from related searches",
        "related to your search",
        "recommended for you",
        "explore more",
        "people also searched",
        "大家还观看了",
        "其他人也观看了",
        "为您推荐",
        "为你推荐",
        "曾經看過",
        "曾经看过",
        "重新觀看",
        "重新观看",
        "繼續觀看",
        "继续观看",
        "您可能感兴趣的新频道",
        "来自相关搜索",
        "來自相關搜尋",
        "你可能也会喜欢",
        "関連する検索",
        "おすすめ",
        "もう一度見る",
        "다른 사용자가 시청한 동영상",
        "맞춤 동영상",
        "다시 감상하기",
        "personas también vieron",
        "para ti",
        "volver a ver",
        "les utilisateurs ont également regardé",
        "pour vous",
        "regarder à nouveau",
        "nutzer haben sich auch angesehen",
        "für dich",
        "noch einmal ansehen",
        "para você",
        "assistir novamente",
        "другие также смотрели",
        "для вас",
        "посмотреть ещё раз",
    )

    fun isIrrelevantShelfTitle(title: String?): Boolean {
        val normalized = title?.trim()?.lowercase(Locale.ROOT) ?: return false
        if (normalized.isEmpty()) return false
        return irrelevantShelfMarkers.any { marker -> normalized.contains(marker) }
    }

    fun queryTokens(query: String): List<String> {
        val trimmed = query.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return emptyList()
        val tokens = LinkedHashSet<String>()
        val asciiWord = StringBuilder()
        val cjkRun = StringBuilder()

        fun flushAscii() {
            if (asciiWord.isNotEmpty()) {
                val word = asciiWord.toString()
                if (word.length >= 2 || word.any(Char::isDigit)) tokens += word
                asciiWord.clear()
            }
        }

        fun flushCjk() {
            if (cjkRun.isNotEmpty()) {
                val run = cjkRun.toString()
                if (run.length == 1) {
                    tokens += run
                } else {
                    tokens += run
                    for (i in 0 until run.length - 1) {
                        tokens += run.substring(i, i + 2)
                    }
                    for (ch in run) {
                        tokens += ch.toString()
                    }
                }
                cjkRun.clear()
            }
        }

        for (ch in trimmed) {
            when {
                Character.isIdeographic(ch.code) ||
                    ch in '\u3040'..'\u30FF' ||
                    ch in '\uAC00'..'\uD7AF' -> {
                    flushAscii()
                    cjkRun.append(ch)
                }
                ch.isLetterOrDigit() -> {
                    flushCjk()
                    asciiWord.append(ch)
                }
                else -> {
                    flushAscii()
                    flushCjk()
                }
            }
        }
        flushAscii()
        flushCjk()
        if (tokens.isEmpty() && trimmed.isNotBlank()) tokens += trimmed
        return tokens.toList()
    }

    fun relevanceScore(query: String, vararg fields: String?): Float {
        val tokens = queryTokens(query)
        if (tokens.isEmpty()) return 1f
        val haystack = fields.filterNotNull()
            .joinToString(" ") { it.lowercase(Locale.ROOT) }
            .trim()
        if (haystack.isEmpty()) return 0f
        val normalizedQuery = query.trim().lowercase(Locale.ROOT)
        if (normalizedQuery.isNotEmpty() && haystack.contains(normalizedQuery)) return 1f
        var matched = 0
        for (token in tokens) {
            if (haystack.contains(token)) matched++
        }
        return matched.toFloat() / tokens.size.toFloat()
    }

    /** Filters weak YouTube Music hits from merged All when enough entries exist; pages <3 stay intact. */
    fun filterRelevantMusicForAll(
        query: String,
        entries: List<MusicEntry>,
        hasVideoResults: Boolean,
    ): List<MusicEntry> {
        if (entries.size < 3 || queryTokens(query).isEmpty()) return entries
        val scored = entries.map { entry ->
            val score = relevanceScore(
                query,
                entry.title,
                entry.subtitle,
                entry.album?.title,
                entry.artists.joinToString(" ") { it.title },
            )
            entry to score
        }
        val anyMatch = scored.any { it.second > 0f }
        if (!anyMatch) {
            // Keep items only if there are no video results to avoid empty blank screen on localized aliases.
            return if (hasVideoResults) emptyList() else entries
        }
        return scored.filter { it.second > 0f }
            .sortedByDescending { it.second }
            .map { it.first }
    }
}
