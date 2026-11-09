package com.hhst.youtubelite.home.data

import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.home.domain.AppendState
import com.hhst.youtubelite.home.domain.HomeContent
import com.hhst.youtubelite.home.domain.HomePage

/** Debug intent names are stable so previews and instrumentation use the same fixtures. */
enum class HomeScenario(val argument: String) {
    Empty("empty"), Feed("feed"), Loading("loading"), Refreshing("refreshing"),
    PaginationLoading("pagination-loading"), PaginationError("pagination-error"), Error("error");

    fun initialContent(): HomeContent = when (this) {
        Empty -> HomeContent.Empty()
        Loading -> HomeContent.Loading
        Error -> HomeContent.Failed
        else -> HomeContent.Feed(
            ContentSource.fixtureCatalog?.homeSamplePage() ?: HomePage(emptyList()),
            refreshing = this == Refreshing,
            append = when (this) {
                PaginationLoading -> AppendState.Loading
                PaginationError -> AppendState.Failed
                else -> AppendState.Idle
            },
        )
    }

    companion object { fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Empty }
}
