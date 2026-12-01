package com.hhst.youtubelite.extractor

import com.liskovsoft.youtubeapi.videoinfo.V2.transportError
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackDiagnosticCodesTest {
    @Test fun classifiedTransportFailuresKeepOnlyFixedLabels() {
        val tls = transportError(SSLHandshakeException("https://example.invalid/?token=secret"))
        assertEquals("transport_tls", PlaybackDiagnosticCodes.code(tls.code))
        assertEquals("SSLHandshakeException", PlaybackDiagnosticCodes.cause(tls.cause))
        val timeout = transportError(SocketTimeoutException("timed out https://example.invalid/private"))
        assertEquals("transport_timeout", PlaybackDiagnosticCodes.code(timeout.code))
        assertEquals("SocketTimeoutException", PlaybackDiagnosticCodes.cause(timeout.cause))
        assertEquals("http_403", PlaybackDiagnosticCodes.code("http_403"))
        assertEquals("LOGIN_REQUIRED", PlaybackDiagnosticCodes.status("LOGIN_REQUIRED"))
        assertEquals("playability_unplayable", PlaybackDiagnosticCodes.code("playability_unplayable"))
    }

    @Test fun unknownProtocolValuesAndMessagesNeverEnterEvidence() {
        for (value in listOf("https://example.invalid/?token=secret", "OK:secret", "http_403:secret",
            "http_099", "http_600", "http_４０３", "SSLHandshakeException-secret")) {
            assertEquals("OTHER", PlaybackDiagnosticCodes.code(value))
            assertEquals("OTHER", PlaybackDiagnosticCodes.status(value))
            assertEquals("OTHER", PlaybackDiagnosticCodes.cause(value))
        }
        assertEquals("SSLHandshakeException", PlaybackDiagnosticCodes.cause("SSLHandshakeException: private-message"))
        assertEquals("UNKNOWN", PlaybackDiagnosticCodes.status(null))
        assertEquals("NONE", PlaybackDiagnosticCodes.code(null))
        assertEquals("NONE", PlaybackDiagnosticCodes.cause(null))
    }
}
