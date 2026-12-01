package com.hhst.youtubelite.core

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.brotli.BrotliInterceptor

/** Negotiate smaller text responses without changing media ranges or explicit encodings. */
internal object YoutubeResponseCompression : Interceptor {
    fun install(client: OkHttpClient): OkHttpClient =
        if (client.interceptors.any { it === this }) client
        else client.newBuilder().addInterceptor(this).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        if (!request.url.isHttps || (host != "youtube.com" && !host.endsWith(".youtube.com")) ||
            request.method == "HEAD" || request.header("Range") != null ||
            request.url.queryParameter("range") != null || request.header("Accept-Encoding") != null) {
            return chain.proceed(request)
        }
        return BrotliInterceptor.intercept(chain)
    }
}
