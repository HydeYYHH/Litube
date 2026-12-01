package com.hhst.youtubelite.player.engine

enum class PlaybackViewport {
    PORTRAIT,
    FULLSCREEN,
    SHORTS,
    PIP,
    MINI,
}

/**
 * Computes the automatic video height ceiling when the user has not manually pinned a quality. Manual quality picks always override this policy.
 */
object AdaptiveQualityPolicy {
    const val DEFAULT_CELLULAR_CAP_HEIGHT = 720
    const val DEFAULT_DISPLAY_CAP_HEIGHT = 1080

    /** Maps physical display short-side pixels to a YouTube standard height tier. */
    fun displayHeightCap(shortSidePx: Int): Int = when {
        shortSidePx <= 0 -> DEFAULT_DISPLAY_CAP_HEIGHT
        shortSidePx <= 720 -> 720
        shortSidePx <= 1080 -> 1080
        shortSidePx <= 1440 -> 1440
        else -> 2160
    }

    fun maxAutoVideoHeight(
        metered: Boolean,
        dataSaver: Boolean,
        viewport: PlaybackViewport,
        cellularCapHeight: Int = DEFAULT_CELLULAR_CAP_HEIGHT,
        displayMaxHeight: Int = DEFAULT_DISPLAY_CAP_HEIGHT,
    ): Int {
        if (dataSaver) {
            return when (viewport) {
                PlaybackViewport.PIP, PlaybackViewport.MINI -> 360
                PlaybackViewport.PORTRAIT, PlaybackViewport.FULLSCREEN, PlaybackViewport.SHORTS -> 480
            }
        }
        val screenCap = if (displayMaxHeight > 0) displayMaxHeight else DEFAULT_DISPLAY_CAP_HEIGHT
        val viewportCap = when (viewport) {
            PlaybackViewport.FULLSCREEN -> screenCap
            PlaybackViewport.SHORTS -> minOf(screenCap, 1080)
            PlaybackViewport.PORTRAIT -> minOf(screenCap, 1080)
            PlaybackViewport.PIP -> 480
            PlaybackViewport.MINI -> 360
        }
        val meteredCap = if (metered && cellularCapHeight > 0) cellularCapHeight else Int.MAX_VALUE
        return minOf(viewportCap, meteredCap)
    }
}
