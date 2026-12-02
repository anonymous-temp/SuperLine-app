package com.superline.app.net

import com.wangzan101.mika.core.search.WebSearchResult
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the client uses connections to our server, and what every request to it carries. */
class ConnectionPolicyTest {
    private fun MockWebServer.loopback() = url("/").newBuilder().host("127.0.0.1").build().toString()

    @Test fun anHttpsEntrySharesOnePoolAndPingsItsConnections() {
        val api = SuperlineClient("https://superline.example/", { "fake-device" }).apiConnections
        assertSame(SuperlineClient.httpsPool, api.connectionPool)
        assertEquals(SuperlineClient.HTTPS_PING_SECONDS * 1000, api.pingIntervalMillis.toLong())
        // A call is never sent twice on its own.
        assertFalse(api.retryOnConnectionFailure)
        assertFalse(api.followRedirects)
    }

    @Test fun aPlainHttpEntryOpensAConnectionForEachCall() {
        val api = SuperlineClient("http://127.0.0.1:8791/", { "fake-device" }).apiConnections
        assertNotSame(SuperlineClient.httpsPool, api.connectionPool)
        assertEquals(0, api.pingIntervalMillis)
        assertFalse(api.retryOnConnectionFailure)
    }

    @Test fun thePolicyFollowsTheCurrentOrigin() {
        val client = SuperlineClient("https://superline.example/", { "fake-device" })
        client.useBase("http://127.0.0.1:8791/")
        assertNotSame(SuperlineClient.httpsPool, client.apiConnections.connectionPool)
    }

    @Test fun everyRequestNamesTheInstalledBuild() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-18","server_time":"2026-11-18T19:00:00+08:00"}"""))
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            server.enqueue(MockResponse().setBody("""{"results":[]}"""))
            val client = SuperlineClient(server.loopback(), { "fake-device" })
            client.today()
            client.post("/app/v1/feedback", buildJsonObject { put("kind", "note") })
            client.webSearch().search("烤串", 3)
            val build = com.wangzan101.mika.BuildConfig.VERSION_CODE.toString()
            repeat(3) { assertEquals(build, server.takeRequest().getHeader(SuperlineClient.APP_BUILD_HEADER)) }
        }
    }

    @Test fun webSearchAsksOurServerWithTheDeviceToken() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse().setBody(
                """{"results":[{"title":"烤串店","url":"https://example.com/shop","snippet":"夜宵"}]}"""))
            val client = SuperlineClient(server.loopback(), { "fake-device" })
            val result = client.webSearch().search("美团 烤串", 3)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals(SuperlineClient.SEARCH_PATH, request.path)
            assertEquals("Bearer fake-device", request.getHeader("Authorization"))
            assertTrue(request.body.readUtf8().contains("美团 烤串"))
            assertEquals("https://example.com/shop", (result as WebSearchResult.Success).hits.single().url)
        }
    }

    @Test fun theProxysTimeHeaderIsReadAsAServerDate() {
        val date = checkNotNull(SuperlineClient.proxyDate("2026-12-02T10:15:30+08:00", "2026-12-02"))
        assertEquals("2026-12-02", date.today)
        assertEquals("2026-12-02", SuperlineClient.proxyDate("2026-12-02T10:15:30+08:00", null)?.today)
        // Read across midnight, or not in the server's zone: not a reading.
        assertNull(SuperlineClient.proxyDate("2026-12-03T00:00:01+08:00", "2026-12-02"))
        assertNull(SuperlineClient.proxyDate("2026-12-02T02:15:30Z", "2026-12-02"))
        assertNull(SuperlineClient.proxyDate("not a time", null))
        assertNull(SuperlineClient.proxyDate(null, "2026-12-02"))
    }
}
