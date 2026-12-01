package com.hhst.youtubelite.player.datasource

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.security.cert.CertificateException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** A peer closing a TLS handshake can be retried before a media response exists. */
internal object MediaHandshakeRetry {
    fun allowed(failure: IOException): Boolean {
        if (failure !is SSLHandshakeException) return false
        val pending = ArrayDeque<Throwable>()
        val seen = mutableSetOf<Throwable>()
        var eof = false
        pending.add(failure)
        while (pending.isNotEmpty()) {
            val cause = pending.removeFirst()
            if (!seen.add(cause)) continue
            if (seen.size > 16 || cause is CertificateException || cause is CertPathValidatorException ||
                cause is SSLPeerUnverifiedException || cause is InterruptedIOException) return false
            if (cause is IOException && cause !is SSLHandshakeException && cause !is EOFException) return false
            if (cause is EOFException) eof = true
            cause.cause?.let(pending::add)
            cause.suppressed.forEach(pending::add)
        }
        return eof
    }
}
