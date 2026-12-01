package com.hhst.youtubelite.player.engine

import com.hhst.youtubelite.extractor.MediaRequestPlan

/** Finite HLS metadata and its captured media identity; selected rendition is resolved before publication. */
data class HlsCastSource(val source: CastSource, val playlistUrl: String, val requestPlan: MediaRequestPlan?, val quality: String?)
