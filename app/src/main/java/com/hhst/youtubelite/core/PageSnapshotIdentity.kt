package com.hhst.youtubelite.core

import com.hhst.youtubelite.data.media.MediaSession
import com.liskovsoft.youtubeapi.videoinfo.V2.ledgerScope

/** Account + locale snapshot key shared across SWR-enabled screens; null in private or pending-restore mode. */
data class PageSnapshotIdentity(val owner: String, val language: String, val region: String) {
    fun query(key: String): String = "$language:$region:$key"

    companion object {
        fun current(): PageSnapshotIdentity? {
            if (MediaSession.privateBrowsing() || MediaSession.hasPendingSignIn()) return null
            val context = MediaSession.snapshot()
            return PageSnapshotIdentity(
                context.copy(generation = 0).ledgerScope(),
                context.language,
                context.region,
            )
        }
    }
}
