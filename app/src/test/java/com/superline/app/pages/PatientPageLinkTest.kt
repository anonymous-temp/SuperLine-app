package com.superline.app.pages

import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class PatientPageLinkTest {
    @Test fun eachPageUsesDeviceAuthOnlyToGetItsPinnedSignedLink() = runBlocking {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val client = SuperlineClient(server.url("/").toString(), { "fake-device" })
            for (page in PatientPage.entries) {
                val url = server.url(page.path + "?t=signed-page-ticket")
                server.enqueue(MockResponse().setBody("""{"url":"$url"}"""))
                assertEquals(url, client.patientPageLink(page))
                val req = server.takeRequest()
                assertEquals("GET", req.method)
                assertEquals("/app/v1/page-link?page=${page.key}", req.path)
                assertEquals("Bearer fake-device", req.getHeader("Authorization"))
                assertFalse("fake-device" in url.toString())
            }
        }
    }

    @Test fun signedUrlCannotChangeOriginPathOrCarryUnexpectedParameters() {
        val origin = "http://trusted.test:8791/".toHttpUrl()
        val policy = PatientPagePolicy(origin, PatientPage.Memory)
        val approved = "http://trusted.test:8791/m/memory?t=signed"
        assertEquals(approved, policy.signedLink(approved)?.toString())
        for (invalid in listOf(
            approved.replace("trusted.test", "other.test"),
            approved.replace("8791", "8792"),
            approved.replace("/m/memory", "/m/trajectory"),
            approved.replace("http:", "https:"),
            approved.replace("trusted.test", "user@trusted.test"),
            "${approved}&extra=1", "${approved}#fragment", approved.substringBefore('?'),
        )) assertNull(invalid, policy.signedLink(invalid))
        assertEquals(PatientPage.Trajectory, policy.linkedPage("http://trusted.test:8791/m/trajectory".toHttpUrl()))
        assertNull(policy.linkedPage("http://trusted.test:8791/m/trajectory?t=signed".toHttpUrl()))
        assertTrue(policy.isResource("http://trusted.test:8791/m/api/memory".toHttpUrl()))
        assertFalse(policy.isResource("http://trusted.test:8791/app/v1/bootstrap".toHttpUrl()))
        assertFalse(policy.isResource("https://example.test/image".toHttpUrl()))
        assertTrue(policy.isExternalSource("https://example.test/article?record=4".toHttpUrl(), "signed"))
        assertFalse(policy.isExternalSource("https://example.test/article?t=signed".toHttpUrl(), "signed"))
        assertFalse(policy.isExternalSource("https://example.test/signed".toHttpUrl(), "signed"))
        assertFalse(policy.isExternalSource("https://example.test/article".toHttpUrl(), "signed", userGesture = false))
    }

    @Test fun expiryReissuesAtMostOncePerLoad() {
        val retry = PageExpiryRetry()
        assertFalse(retry.take(500))
        assertTrue(retry.take(401))
        assertFalse(retry.take(403))
        assertFalse(retry.take(401))
    }
}
