package com.hhst.youtubelite.player.surface

/**
 * Enter: watch visible, system auto-rotate on, physical landscape, and nothing (mini / PiP / cast / lock /
 * a fresh manual exit) holds the embedded player. Exit: only the auto-entered session leaves on physical
 * portrait — manual fullscreen stays until the user leaves it.
 */
object AutoFullscreen {

    enum class Band { PORTRAIT, LANDSCAPE, OTHER }

    fun band(degrees: Int): Band = when {
        degrees < 0 -> Band.OTHER
        physicalLandscape(degrees) -> Band.LANDSCAPE
        physicalPortrait(degrees) -> Band.PORTRAIT
        else -> Band.OTHER
    }

    private fun physicalLandscape(degrees: Int): Boolean {
        if (degrees < 0) return false
        val d = degrees % 360
        return d in 60..120 || d in 240..300
    }

    private fun physicalPortrait(degrees: Int): Boolean {
        if (degrees < 0) return false
        val d = degrees % 360
        return d <= 30 || d >= 330 || d in 150..210
    }

    fun shouldEnter(
        watchVisible: Boolean,
        systemAutoRotate: Boolean,
        fullscreen: Boolean,
        pip: Boolean,
        mini: Boolean,
        casting: Boolean,
        locked: Boolean,
        physicalLandscape: Boolean,
        suppressed: Boolean,
    ): Boolean = watchVisible &&
        systemAutoRotate &&
        !fullscreen &&
        !pip &&
        !mini &&
        !casting &&
        !locked &&
        physicalLandscape &&
        !suppressed

    fun shouldExit(
        fullscreen: Boolean,
        autoEntered: Boolean,
        locked: Boolean,
        physicalPortrait: Boolean,
        systemAutoRotate: Boolean = true,
        watchVisible: Boolean = true,
    ): Boolean = fullscreen && autoEntered && !locked && physicalPortrait && systemAutoRotate && watchVisible
}
