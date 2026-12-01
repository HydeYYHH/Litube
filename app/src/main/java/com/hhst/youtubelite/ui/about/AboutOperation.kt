package com.hhst.youtubelite.ui.about

enum class AboutOperation {
    CheckUpdate, ClearCache, ShareLogs, SaveLogs;

    fun canStart(pending: Set<AboutOperation>): Boolean = when (this) {
        ShareLogs, SaveLogs -> ShareLogs !in pending && SaveLogs !in pending
        else -> this !in pending
    }
}
