package com.hhst.youtubelite.player.datasource

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaHandshakeRetryTest {
    @Test fun onlyAnEofDuringTheHandshakeIsEligible() {
        assertTrue(MediaHandshakeRetry.allowed(handshake(EOFException())))
        listOf(IOException(), EOFException(), SSLProtocolException("protocol"), SSLHandshakeException("without EOF"),
            SocketTimeoutException(), InterruptedIOException(), SSLPeerUnverifiedException("peer"))
            .forEach { assertFalse(MediaHandshakeRetry.allowed(it)) }
    }

    @Test fun validationFailuresAndTimeoutsCannotHideBehindAnEofCauseOrSuppressedFailure() {
        listOf(CertificateException(), CertPathValidatorException(), SSLPeerUnverifiedException("peer"),
            SocketTimeoutException(), InterruptedIOException(), SSLProtocolException("protocol"), IOException()).forEach { rejected ->
            val eof = EOFException().apply { initCause(rejected) }
            assertFalse(MediaHandshakeRetry.allowed(handshake(eof)))
            assertFalse(MediaHandshakeRetry.allowed(handshake(EOFException()).apply { addSuppressed(rejected) }))
        }
    }

    private fun handshake(cause: Throwable) = SSLHandshakeException("Controlled handshake closure").apply { initCause(cause) }
}
