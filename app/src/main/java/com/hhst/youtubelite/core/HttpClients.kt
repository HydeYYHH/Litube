package com.hhst.youtubelite.core

import com.hhst.youtubelite.diagnostics.DiagnosticNetwork
import okhttp3.OkHttpClient

/**
 * Single entry point for production OkHttp client construction.
 *
 * Add transport-wide interceptors, DNS/SSL policy or listeners only in [builder];
 * every top-level client starts there, and [derive] inherits them from its base.
 * Callers that need timeouts, redirects or endpoint-specific interceptors derive
 * from an existing factory-created client instead of constructing a new builder.
 */
object HttpClients {
    fun builder(): OkHttpClient.Builder =
        DiagnosticNetwork.install(OkHttpClient.Builder())

    fun create(configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient =
        builder().apply(configure).build()

    fun derive(base: OkHttpClient, configure: OkHttpClient.Builder.() -> Unit): OkHttpClient =
        base.newBuilder().apply(configure).build()
}
