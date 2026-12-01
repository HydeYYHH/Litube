package com.hhst.youtubelite.extractor

import java.util.Locale

/** Only these fixed protocol/transport labels may enter startup evidence. */
internal object PlaybackDiagnosticCodes {
    private val statuses = setOf("OK", "UNPLAYABLE", "ERROR", "LIVE_STREAM_OFFLINE", "LOGIN_REQUIRED",
        "AGE_CHECK_REQUIRED", "AGE_VERIFICATION_REQUIRED", "CONTENT_CHECK_REQUIRED")
    private val codes = setOf("cancelled", "invalid_request", "invalid_video_id", "invalid_json", "empty_player_response",
        "response_too_large", "traffic_challenge", "playability_bot_check", "no_matching_format", "no_playable_source",
        "expired_player_source", "challenge_failed", "script_load_failed", "missing_player_script", "empty_player_script",
        "transport_dns", "transport_connect", "transport_tls", "transport_timeout", "transport_unreachable",
        "transport_protocol", "transport_socket", "transport_io", "transport_failed") +
        statuses.filter { it != "OK" }.map { "playability_${it.lowercase(Locale.ROOT)}" }
    private val causes = setOf("IOException", "EOFException", "InterruptedIOException", "InterruptedException",
        "SocketException", "SocketTimeoutException", "ConnectException", "UnknownHostException",
        "NoRouteToHostException", "PortUnreachableException", "SSLException", "SSLHandshakeException",
        "SSLProtocolException", "SSLPeerUnverifiedException", "ProtocolException", "HttpRetryException",
        "RequestException", "IllegalStateException", "IllegalArgumentException")

    fun status(value: String?): String = if (value == null) "UNKNOWN" else value.takeIf(statuses::contains) ?: "OTHER"
    fun code(value: String?): String {
        if (value == null) return "NONE"
        if (value in codes) return value
        val http = value.removePrefix("http_")
        return if (value.startsWith("http_") && http.length == 3 && http.all { it in '0'..'9' } &&
            http.toIntOrNull()?.let { it in 100..599 } == true) value else "OTHER"
    }
    fun cause(value: String?): String = if (value == null) "NONE" else
        value.substringBefore(':').takeIf(causes::contains) ?: "OTHER"
}
