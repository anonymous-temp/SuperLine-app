package com.superline.app.release

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicReleaseTest {
    @Test fun enrollmentAndRecoveryRequireConsentToAKnownVersion() {
        assertFalse(consentAllowsConnection(null, checked = true))
        assertFalse(consentAllowsConnection("2026-11", checked = false))
        assertTrue(consentAllowsConnection("2026-11", checked = true))
        assertFalse(consentAllowsConnection("2026-11", checked = true, recovering = true, recoveryCode = " "))
        assertFalse(consentAllowsConnection("2026-11", checked = false, recovering = true, recoveryCode = "code"))
        assertTrue(consentAllowsConnection("2026-11", checked = true, recovering = true, recoveryCode = "code"))
    }

    @Test fun comparesAndroidVersionCodesAndEnforcesTheInclusiveMinimum() {
        val manifest = ReleaseManifest("1.0.10", 110, 101, "/downloads/app.apk", emptyList(), "2026-11")
        assertEquals(UpdateNeed.Required, manifest.updateFor(100))
        assertEquals(UpdateNeed.Available, manifest.updateFor(101))
        assertEquals(UpdateNeed.Available, manifest.updateFor(109))
        assertEquals(UpdateNeed.Current, manifest.updateFor(110))
        assertEquals(UpdateNeed.Current, manifest.updateFor(111))
    }

    @Test fun feedbackOmitsBlankContactAndTrimsFields() {
        val noContact = feedbackBody("  suggestion  ", " ", "1.0.1", "15")
        val withContact = feedbackBody("suggestion", " contact@example.invalid ", "1.0.1", "15")
        assertEquals(Json.parseToJsonElement("""{"text":"suggestion","app_version":"1.0.1","android_version":"15"}"""), noContact)
        assertEquals(Json.parseToJsonElement("""{"text":"suggestion","contact":"contact@example.invalid","app_version":"1.0.1","android_version":"15"}"""), withContact)
    }

    @Test fun onlyFeedbackSendsTheBearerAndAcceptsAnEmptySuccess() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            server.enqueue(MockResponse().setBody("""{"version":"2026-11"}"""))
            server.enqueue(MockResponse().setBody("{}"))
            server.enqueue(MockResponse().setBody("<h1>Privacy</h1>"))
            server.enqueue(MockResponse().setResponseCode(204))

            assertEquals("2026-11", client.legalVersion())
            client.releaseManifest()
            assertEquals("<h1>Privacy</h1>", client.legalHtml(LegalDocument.Privacy.path))
            for (path in listOf("/legal/version", "/app/v1/version", "/legal/privacy")) {
                val request = server.takeRequest()
                assertEquals(path, request.path)
                assertNull(request.getHeader("Authorization"))
            }
            val body = feedbackBody("suggestion", "contact@example.invalid", "1.0.1", "15")
            client.sendFeedback(body)
            val feedback = server.takeRequest()
            assertEquals("/app/v1/feedback", feedback.path)
            assertEquals("POST", feedback.method)
            assertEquals("Bearer $FAKE_TOKEN", feedback.getHeader("Authorization"))
            assertFalse(feedback.headers.toString().contains("contact@example.invalid"))
            assertEquals(body.toString(), feedback.body.readUtf8())
        }
    }
}
