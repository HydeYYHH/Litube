package com.hhst.youtubelite.downloader.engine

/**
 * FGS type selection: API 35+ long mux uses [MEDIA_PROCESSING], save uses [DATA_SYNC];
 * API 34+ transfer is a user-initiated Job, not this type; below API 35 best declared type is dataSync (API 29+); API 26–28 have no FGS types.
 */
object DownloadForegroundTypes {
    /** [android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC] */
    const val DATA_SYNC = 1

    /** [android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING] (API 35) */
    const val MEDIA_PROCESSING = 0x00002000

    const val NONE = 0

    fun forWork(sdk: Int, kind: DownloadWorkKind): Int = when (kind) {
        DownloadWorkKind.TRANSFER -> {
            if (sdk >= 29) DATA_SYNC else NONE
        }
        DownloadWorkKind.MUX, DownloadWorkKind.FINALIZE -> {
            if (sdk >= 35) MEDIA_PROCESSING else if (sdk >= 29) DATA_SYNC else NONE
        }
        DownloadWorkKind.SAVE -> {
            if (sdk >= 29) DATA_SYNC else NONE
        }
    }
}
