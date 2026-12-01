package com.hhst.youtubelite.cast

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class DlnaDashCapabilityTest {
    private fun description(manager: Boolean = true) = """
        <root xmlns="urn:schemas-upnp-org:device-1-0"><URLBase>http://127.0.0.1:1234/root/</URLBase><device>
        <friendlyName>Isolated renderer</friendlyName><serviceList>
        <service><serviceType>urn:schemas-upnp-org:service:AVTransport:2</serviceType><controlURL>../av</controlURL></service>
        ${if (manager) "<service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:2</serviceType><controlURL>../cm</controlURL></service>" else ""}
        </serviceList></device></root>
    """.trimIndent()
    private fun response(values: String = "") = MockResponse().setBody(
        "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>$values</s:Body></s:Envelope>")
    private fun renderer(server: MockWebServer, manager: Boolean = true) = requireNotNull(DlnaDescription.parse(
        description(manager).replace("http://127.0.0.1:1234/root/", server.url("/root/").toString()).toByteArray(), server.url("/desc")))

    @Test fun advertisedHttpDashAndExplicitWildcardsAreAccepted() {
        assertTrue(DlnaProtocolInfo.supportsDash("http-get:*:video/mp4:*,http-get:*:application/dash+xml:*"))
        assertTrue(DlnaProtocolInfo.supportsDash("HTTP-GET:*:APPLICATION/DASH+XML; charset=utf-8:*"))
        assertTrue(DlnaProtocolInfo.supportsDash("http-get:*:*:*"))
    }

    @Test fun unrelatedTransportsFormatsAndMalformedEntriesNeverEnableDash() {
        for (value in listOf("", "http-get:*:video/mp4:*", "rtsp:*:application/dash+xml:*",
            "http-get:*:application/dash+xml", "http-get::application/dash+xml:*", "http-get:*:application/dash+xml:")) {
            assertFalse(value, DlnaProtocolInfo.supportsDash(value))
        }
    }

    @Test fun descriptionResolvesEachServicesOwnControlAddress() {
        MockWebServer().use { server ->
            val target = renderer(server)
            assertEquals(server.url("/av"), target.control)
            assertEquals(server.url("/cm"), target.connectionManagerControl)
            assertEquals("urn:schemas-upnp-org:service:ConnectionManager:2", target.connectionManagerType)
        }
    }

    @Test fun aLegacyRendererNeedsNoExtraCapabilityRequest(): Unit = runBlocking {
        MockWebServer().use { server ->
            val transport = DlnaTransport(OkHttpClient())
            try { assertFalse(transport.supportsDash(renderer(server, manager = false))); assertEquals(0, server.requestCount) }
            finally { transport.close() }
        }
    }

    @Test fun capabilityQueryUsesConnectionManagerWithoutSendingPlaybackCommands(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response("<Sink>http-get:*:application/dash+xml:*</Sink>"))
            val transport = DlnaTransport(OkHttpClient())
            try {
                assertTrue(transport.supportsDash(renderer(server)))
                val request = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                assertEquals("/cm", request.path)
                assertEquals("\"urn:schemas-upnp-org:service:ConnectionManager:2#GetProtocolInfo\"", request.getHeader("SOAPAction"))
                val body = request.body.readUtf8()
                assertFalse(body.contains("InstanceID")); assertFalse(body.contains("SetAVTransportURI")); assertFalse(body.contains("<Play"))
                assertEquals(1, server.requestCount)
            } finally { transport.close() }
        }
    }

    @Test fun sourceCapabilitiesDoNotStandInForSinkCapabilities(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response("<Source>http-get:*:application/dash+xml:*</Source><Sink>http-get:*:video/mp4:*</Sink>"))
            val transport = DlnaTransport(OkHttpClient())
            try { assertFalse(transport.supportsDash(renderer(server))) } finally { transport.close() }
        }
    }

    @Test fun queriedRendererStillReceivesTheExactDashMimeAndOrdinaryTransportCommands(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response("<Sink>http-get:*:application/dash+xml:*</Sink>"))
            server.enqueue(response()); server.enqueue(response())
            val transport = DlnaTransport(OkHttpClient())
            val target = renderer(server)
            try {
                assertTrue(transport.supportsDash(target))
                assertTrue(transport.cast(target, "http://phone/manifest.mpd?g=7", "HD source", "application/dash+xml"))
                val requests = List(3) { requireNotNull(server.takeRequest(3, TimeUnit.SECONDS)) }
                assertTrue(requests[1].getHeader("SOAPAction").orEmpty().endsWith("#SetAVTransportURI\""))
                assertTrue(requests[1].body.readUtf8().contains("http-get:*:application/dash+xml:*"))
                assertTrue(requests[2].getHeader("SOAPAction").orEmpty().endsWith("#Play\""))
                assertEquals(listOf("/cm", "/av", "/av"), requests.map { it.path })
            } finally { transport.close() }
        }
    }

    @Test fun cancellingCapabilityReadCancelsItsActualCallWithoutSendingAMutation(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val cancelled = AtomicInteger()
            val http = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.incrementAndGet() }
            }).build()
            val transport = DlnaTransport(http)
            try {
                val read = async(Dispatchers.Default) { transport.supportsDash(renderer(server)) }
                val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                assertTrue(request.getHeader("SOAPAction").orEmpty().contains("#GetProtocolInfo"))
                read.cancelAndJoin()
                assertEquals(1, cancelled.get())
                assertEquals(1, server.requestCount)
            } finally { transport.close() }
        }
    }
}
