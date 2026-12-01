package com.hhst.youtubelite.core

import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test

class CachingDnsTest {
    private fun dnsOf(block: (String) -> List<InetAddress>): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = block(hostname)
    }

    private fun ipv4(host: String, last: Int): InetAddress =
        InetAddress.getByAddress(host, byteArrayOf(142.toByte(), 250.toByte(), 1, last.toByte()))

    private fun ipv6(host: String, last: Int): InetAddress =
        InetAddress.getByAddress(
            host,
            byteArrayOf(0x26, 0x07, 0xf8.toByte(), 0xb0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, last.toByte()),
        )

    @Test fun cachesLookupsWithinTtlAndInvalidatesOnClear() {
        var now = 1_000L
        val calls = AtomicInteger()
        val addr = ipv4("www.youtube.com", 1)
        val dns = CachingDns(
            delegate = dnsOf { calls.incrementAndGet(); listOf(addr) },
            ttlMs = 60_000L,
            clock = { now },
        )

        assertEquals(listOf(addr), dns.lookup("www.youtube.com"))
        assertEquals(listOf(addr), dns.lookup("WWW.YOUTUBE.COM"))
        assertEquals(1, calls.get())

        now += 61_000L
        assertEquals(listOf(addr), dns.lookup("www.youtube.com"))
        assertEquals(2, calls.get())

        dns.clear()
        assertEquals(listOf(addr), dns.lookup("www.youtube.com"))
        assertEquals(3, calls.get())
    }

    @Test fun interleavesIpv6AndIpv4AndDemotesFailingFamily() {
        val now = 1_000L
        val v6a = ipv6("www.youtube.com", 1)
        val v6b = ipv6("www.youtube.com", 2)
        val v4a = ipv4("www.youtube.com", 10)
        val v4b = ipv4("www.youtube.com", 20)
        val dns = CachingDns(
            delegate = dnsOf { listOf(v6a, v6b, v4a, v4b) },
            ttlMs = 60_000L,
            clock = { now },
        )

        assertEquals(listOf(v6a, v4a, v6b, v4b), dns.lookup("www.youtube.com"))

        dns.reportConnectFailure(v6a)
        assertEquals(listOf(v6a, v4a, v6b, v4b), dns.lookup("www.youtube.com"))
        dns.reportConnectFailure(v6b)
        assertEquals(listOf(v4a, v6a, v4b, v6b), dns.lookup("www.youtube.com"))

        dns.reportConnectSuccess(v6a)
        assertEquals(listOf(v6a, v4a, v6b, v4b), dns.lookup("www.youtube.com"))

        dns.reportConnectFailure(v6a)
        dns.reportConnectFailure(v6b)
        assertEquals(listOf(v4a, v6a, v4b, v6b), dns.lookup("www.youtube.com"))
        dns.clear()
        assertEquals(listOf(v6a, v4a, v6b, v4b), dns.lookup("www.youtube.com"))
    }
}
