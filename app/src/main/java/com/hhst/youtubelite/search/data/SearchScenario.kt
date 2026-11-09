package com.hhst.youtubelite.search.data

import com.hhst.youtubelite.search.domain.SearchContent

/** Debug intent names are stable so previews and instrumentation use the same fixtures. */
enum class SearchScenario(val argument: String) {
    Results("results"), Empty("empty"), Loading("loading"), Error("error");

    fun initialContent(query: String): SearchContent = when (this) {
        Results, Loading -> SearchContent.Loading
        Empty -> SearchContent.Empty(query)
        Error -> SearchContent.Failed
    }

    /** Only the ordinary results entry loads the local fixture; other states are pinned previews. */
    fun loadsResults(): Boolean = this == Results

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Results
    }
}
