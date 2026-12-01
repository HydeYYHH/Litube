package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.*
import org.junit.Assert.*
import org.junit.Test

class AnonymousHomeIdentityTest {
    private fun document(visitor: String) = """<script>ytcfg.set({"VISITOR_DATA":"$visitor","LOGGED_IN":false});</script>"""
    @Test fun visitorBootstrapRetainsOnlyAnonymousResponseCookies() {
        val http = object : HttpClient {
            override fun execute(request: HttpRequest) = HttpReply(200, document("paired"),
                mapOf("Set-Cookie" to "VISITOR_INFO1_LIVE=visitor; Path=/, SID=secret; Path=/, YSC=session; Path=/"))
        }
        val visitor = loadVisitorSession(RequestContext(), http).requireValue()
        assertTrue(visitor.cookies.contains("VISITOR_INFO1_LIVE=visitor"))
        assertTrue(visitor.cookies.contains("YSC=session"))
        assertFalse(visitor.cookies.split(';').any { it.trim().startsWith("SID=") })
        assertFalse(visitor.toString().contains("visitor"))
        assertTrue(runCatching { VisitorSession("SID=secret", "paired") }.isFailure)
    }

    @Test fun bootstrapUsesTheWebDocumentWithoutMixingAnOldVisitorWithANewCookie() {
        var calls = 0
        val http = object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply {
                calls++
                assertTrue(request.url.startsWith("https://www.youtube.com/?"))
                assertTrue(request.headers.getValue("User-Agent").contains("Chrome"))
                assertNull(request.headers["Authorization"])
                return HttpReply(200, document("paired"), mapOf("Set-Cookie" to "VISITOR_INFO1_LIVE=new; Path=/"))
            }
        }
        val visitor = loadVisitorSession(RequestContext(visitor = "old"), http).requireValue()
        val context = visitor.requestContext(generation = 7)
        assertEquals("paired", context.visitor)
        assertTrue(context.visitorCookie!!.contains("VISITOR_INFO1_LIVE=new"))
        assertEquals(7L, context.generation)
        assertEquals(RequestFailure.AUTH, loadVisitorSession(catalogAccountContext(), http).error?.kind)
        assertEquals(1, calls)
    }

    @Test fun missingDocumentIdentityIsAnExplicitFailure() {
        val http = object : HttpClient {
            override fun execute(request: HttpRequest) = HttpReply(200, "unsupported browser",
                mapOf("Set-Cookie" to "VISITOR_INFO1_LIVE=new; Path=/"))
        }
        val result = loadVisitorSession(RequestContext(visitor = "existing"), http)
        assertEquals(RequestFailure.PARSE, result.error?.kind)
        assertNull(result.value)
    }

    @Test fun renewingSessionCookiesPreservesTheStoredVisitorCookie() {
        val original = RequestContext(visitorCookie = "VISITOR_INFO1_LIVE=same; YSC=old")
        val http = object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply {
                assertTrue(request.headers.getValue("Cookie").contains("VISITOR_INFO1_LIVE=same"))
                return HttpReply(200, document("canonical"), mapOf("Set-Cookie" to "YSC=new; Path=/"))
            }
        }
        val refreshed = loadVisitorSession(original, http).requireValue()
        assertEquals("canonical", refreshed.visitorData)
        assertTrue(refreshed.cookies.contains("VISITOR_INFO1_LIVE=same"))
        assertTrue(refreshed.cookies.contains("YSC=new"))
    }
}
