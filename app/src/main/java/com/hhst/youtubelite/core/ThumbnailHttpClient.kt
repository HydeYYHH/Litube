package com.hhst.youtubelite.core

import com.hhst.youtubelite.diagnostics.DiagnosticNetwork
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.Cache
import okhttp3.CookieJar
import okhttp3.OkHttpClient

/** Reuse the warmed transport without carrying API interceptors or account state into image requests. */
internal fun thumbnailHttpClient(
    shared: OkHttpClient?,
    cache: Cache,
): OkHttpClient {
    val builder = shared?.newBuilder() ?: OkHttpClient.Builder()
    builder.interceptors().clear()
    builder.networkInterceptors().clear()
    builder.cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE)
    return DiagnosticNetwork.install(builder)
        .followRedirects(false).followSslRedirects(false)
        .cache(cache)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS)
        .build()
}
