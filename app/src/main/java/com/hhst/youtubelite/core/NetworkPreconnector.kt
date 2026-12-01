package com.hhst.youtubelite.core

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Cold-start DNS + TLS + HTTP/2 connection warmer on the shared OkHttp pool.
 * Uses zero-body HEAD probes on dedicated daemon threads with short timeouts so startup connections
 * are ready before the first Home/Watch request without ever blocking app launch or interfering with proxies/VPNs.
 */
object NetworkPreconnector {
    private val started = AtomicBoolean(false)
    private val executor by lazy {
        Executors.newFixedThreadPool(3) { runnable ->
            Thread(runnable, "net-preconnect").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
    }

    private val WARM_URLS = listOf(
        "https://www.youtube.com/generate_204",
        "https://i.ytimg.com/generate_204",
        "https://yt3.ggpht.com/generate_204",
    )

    private const val HOST_COOLDOWN_MS = 30_000L
    private const val MAX_WARMED_HOSTS = 24
    private val warmedHosts = LinkedHashMap<String, Long>(MAX_WARMED_HOSTS, 0.75f, true)
    @Volatile private var cachedBase: OkHttpClient? = null
    @Volatile private var cachedProbe: OkHttpClient? = null

    private fun probeClientFor(http: OkHttpClient): OkHttpClient {
        if (cachedBase === http) cachedProbe?.let { return it }
        return synchronized(this) {
            if (cachedBase === http) cachedProbe?.let { return@synchronized it }
            http.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .callTimeout(4, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
                .also {
                    cachedBase = http
                    cachedProbe = it
                }
        }
    }

    fun preconnect(http: OkHttpClient, dataSaver: () -> Boolean = { false }) {
        if (dataSaver() || !started.compareAndSet(false, true)) return
        val probeClient = probeClientFor(http)
        WARM_URLS.forEach { url ->
            executor.execute {
                runCatching {
                    probeClient.newCall(
                        Request.Builder().url(url).head().header("Accept-Encoding", "identity").build(),
                    ).execute().close()
                }
            }
        }
    }

    /** Warms DNS + TLS for a media CDN host (e.g. `rr*.googlevideo.com`) with 30s dedupe cooldown. */
    fun preconnectHost(http: OkHttpClient, host: String) {
        if (host.isBlank() || host.any { it.isWhitespace() || it == '/' || it == '@' || it == ':' }) return
        val now = System.currentTimeMillis()
        val shouldWarm = synchronized(warmedHosts) {
            val prev = warmedHosts[host]
            if (prev != null && now - prev < HOST_COOLDOWN_MS) {
                false
            } else {
                warmedHosts[host] = now
                while (warmedHosts.size > MAX_WARMED_HOSTS) warmedHosts.remove(warmedHosts.keys.first())
                true
            }
        }
        if (!shouldWarm) return
        val probeClient = probeClientFor(http)
        executor.execute {
            runCatching {
                probeClient.newCall(
                    Request.Builder().url("https://$host/generate_204").head()
                        .header("Accept-Encoding", "identity").build(),
                ).execute().close()
            }
        }
    }
}
