package com.hhst.youtubelite.content

import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class KeywordFilterRules(val enabled: Boolean = false, val keywords: List<String> = emptyList()) {
    val active: Boolean get() = enabled && keywords.isNotEmpty()

    fun blocks(vararg text: String?): Boolean = active && text.any { value ->
        value != null && keywords.any { keyword -> value.contains(keyword, ignoreCase = true) }
    }
}

data class KeywordFilterState(val rules: KeywordFilterRules = KeywordFilterRules(), val revision: Long = 0)

/** Local display policy shared by every content exit, including playback and deep links. */
object KeywordFilters {
    private val mutable = MutableStateFlow(KeywordFilterState())
    val state: StateFlow<KeywordFilterState> = mutable.asStateFlow()
    fun blocks(vararg text: String?): Boolean = mutable.value.rules.blocks(*text)

    fun update(rules: KeywordFilterRules) {
        val normalized = rules.copy(keywords = normalizeKeywordLines(rules.keywords.joinToString("\n")))
        mutable.update { current ->
            if (current.rules == normalized) current else KeywordFilterState(normalized, current.revision + 1)
        }
    }
}

fun normalizeKeywordLines(text: String): List<String> = text.lineSequence().map(String::trim)
    .filter(String::isNotEmpty).distinctBy { it.lowercase(Locale.ROOT) }.toList()

/** A display policy decision; never carries the content or the matching keyword. */
class KeywordFilteredContentException : RuntimeException("keyword_filtered")
