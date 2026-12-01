package com.hhst.youtubelite.cast

data class DlnaMediaCapabilities(val dash: Boolean = false, val hls: Boolean = false)

/** Only advertised HTTP media formats qualify; AVTransport availability says nothing about DASH. */
internal object DlnaProtocolInfo {
    fun supportsDash(sink: String): Boolean = supports(sink, setOf("application/dash+xml"))
    fun supportsHls(sink: String): Boolean = supports(sink, setOf("application/vnd.apple.mpegurl", "application/x-mpegurl"))
    private fun supports(sink: String, types: Set<String>): Boolean = sink.split(',').any { entry ->
        val fields = entry.trim().split(':', limit = 4).map(String::trim)
        fields.size == 4 && fields.all(String::isNotEmpty) && fields[0].equals("http-get", true) &&
            fields[2].trim().substringBefore(';').trim().let {
                it == "*" || types.any { type -> it.equals(type, true) }
            }
    }
}
