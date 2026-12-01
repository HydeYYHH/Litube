package com.hhst.youtubelite.downloader.engine

class RecordingNotificationPort(
    var enabled: Boolean = true,
) : DownloadNotificationPort {
    val posted = mutableListOf<Pair<Int, DownloadNotificationPayload>>()
    val cancelled = mutableListOf<Int>()

    override fun notify(id: Int, payload: DownloadNotificationPayload) {
        if (!enabled) return
        posted += id to payload
    }

    override fun cancel(id: Int) { cancelled += id }

    override fun areNotificationsEnabled(): Boolean = enabled
}
