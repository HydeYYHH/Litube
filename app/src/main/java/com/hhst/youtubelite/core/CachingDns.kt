package com.hhst.youtubelite.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import okhttp3.Dns

/**
 * Route-aware short-TTL in-memory DNS cache over [Dns.SYSTEM]: RFC 8305 IPv4/IPv6 interleaving
 * (avoids multi-IPv6 blackhole stalls) and per-network failing-family demotion from OkHttp telemetry.
 */
class CachingDns(
    private val delegate: Dns = Dns.SYSTEM,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) : Dns {
    private data class Entry(val addresses: List<InetAddress>, val expiresAtMs: Long)

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) = size > maxEntries
    }
    private var v4ConsecutiveFailures = 0
    private var v6ConsecutiveFailures = 0
    private var v4DemotedUntilMs = 0L
    private var v6DemotedUntilMs = 0L

    fun bindNetworkCallbacks(context: Context) {
        runCatching {
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = clear()
                override fun onLost(network: Network) = clear()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = clear()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(callback)
            }
        }
    }

    fun clear() = synchronized(lock) {
        cache.clear()
        v4ConsecutiveFailures = 0
        v6ConsecutiveFailures = 0
        v4DemotedUntilMs = 0L
        v6DemotedUntilMs = 0L
    }

    fun reportConnectFailure(address: InetAddress) {
        val now = clock()
        synchronized(lock) {
            when (address) {
                is Inet6Address -> if (++v6ConsecutiveFailures >= DEMOTE_FAILURE_THRESHOLD) v6DemotedUntilMs = now + FAMILY_DEMOTE_MS
                is Inet4Address -> if (++v4ConsecutiveFailures >= DEMOTE_FAILURE_THRESHOLD) v4DemotedUntilMs = now + FAMILY_DEMOTE_MS
            }
        }
    }

    fun reportConnectSuccess(address: InetAddress) {
        synchronized(lock) {
            when (address) {
                is Inet6Address -> { v6ConsecutiveFailures = 0; v6DemotedUntilMs = 0L }
                is Inet4Address -> { v4ConsecutiveFailures = 0; v4DemotedUntilMs = 0L }
            }
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val key = hostname.lowercase()
        val now = clock()
        synchronized(lock) {
            val hit = cache[key]
            if (hit != null && hit.expiresAtMs > now) return orderAddressesLocked(hit.addresses, now)
            if (hit != null) cache.remove(key)
        }
        val resolved = delegate.lookup(hostname)
        if (resolved.isEmpty()) return resolved
        return synchronized(lock) {
            val ts = clock()
            cache[key] = Entry(resolved, ts + ttlMs)
            orderAddressesLocked(resolved, ts)
        }
    }

    private fun orderAddressesLocked(addresses: List<InetAddress>, now: Long): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        val v4Demoted = v4DemotedUntilMs > now
        val v6Demoted = v6DemotedUntilMs > now
        val preferIpv4 = when {
            v6Demoted && !v4Demoted -> true
            v4Demoted && !v6Demoted -> false
            else -> addresses.first() is Inet4Address
        }
        return interleaveByFamily(addresses, preferIpv4)
    }

    companion object {
        const val DEFAULT_TTL_MS = 60_000L
        const val MAX_ENTRIES = 64
        const val DEMOTE_FAILURE_THRESHOLD = 2
        const val FAMILY_DEMOTE_MS = 120_000L

        internal fun interleaveByFamily(addresses: List<InetAddress>, preferIpv4: Boolean): List<InetAddress> {
            val v4 = ArrayList<InetAddress>(addresses.size)
            val v6 = ArrayList<InetAddress>(addresses.size)
            var other: ArrayList<InetAddress>? = null
            for (addr in addresses) {
                when (addr) {
                    is Inet4Address -> v4.add(addr)
                    is Inet6Address -> v6.add(addr)
                    else -> (other ?: ArrayList<InetAddress>(2).also { other = it }).add(addr)
                }
            }
            if (v4.isEmpty() || v6.isEmpty()) return addresses
            val primary = if (preferIpv4) v4 else v6
            val secondary = if (preferIpv4) v6 else v4
            val result = ArrayList<InetAddress>(addresses.size)
            for (i in 0 until maxOf(primary.size, secondary.size)) {
                if (i < primary.size) result.add(primary[i])
                if (i < secondary.size) result.add(secondary[i])
            }
            other?.let(result::addAll)
            return result
        }
    }
}
