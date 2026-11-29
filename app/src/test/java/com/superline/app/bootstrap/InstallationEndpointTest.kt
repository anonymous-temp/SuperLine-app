package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.superline.app.pages.PatientPage
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class InstallationEndpointTest {
    @Test fun authenticatedAdvertisementSwitchesExistingClientAndSurvivesRestart() = runBlocking {
        localServer().use { old ->
            localServer().use { next ->
                val builtIn = old.loopbackUrl("/").toString()
                val replacement = next.loopbackUrl("/").toString()
                var stored: String? = null
                val client = SuperlineClient(builtIn, { FAKE_TOKEN })
                val endpoint = InstallationEndpoint(client, builtIn) { stored = it }
                old.enqueue(MockResponse().setBody(old.bootstrap().dropLast(1) + ""","api_base":"$replacement"}"""))
                next.enqueue(MockResponse().setBody(next.bootstrap()))
                val selected = endpoint.bootstrap(null)

                assertEquals(builtIn, client.apiBase)
                assertNull(stored)
                endpoint.activate(selected)
                assertEquals(replacement, stored)
                assertEquals(next.loopbackUrl("/m/memory").toString(), selected.config.pages.memory)
                assertEquals(next.loopbackUrl("/v1").toString(), selected.config.model.baseUrl)
                assertEquals(next.loopbackUrl("/mcp").toString(), client.managedMcpUrl)
                assertEquals("Bearer $FAKE_TOKEN", old.takeRequest().getHeader("Authorization"))
                val probe = next.takeRequest()
                assertEquals("/app/v1/bootstrap", probe.path)
                assertEquals("Bearer $FAKE_TOKEN", probe.getHeader("Authorization"))

                next.enqueue(MockResponse().setBody("""{"today":"2026-11-18","server_time":"2026-11-18T08:00:00+08:00"}"""))
                assertEquals("2026-11-18", client.today().today)
                assertEquals("/app/v1/today", next.takeRequest().path)
                val signed = next.loopbackUrl("/m/memory?t=test-ticket")
                next.enqueue(MockResponse().setBody("""{"url":"$signed"}"""))
                assertEquals(signed, client.patientPageLink(PatientPage.Memory))
                assertEquals("/app/v1/page-link?page=memory", next.takeRequest().path)

                next.enqueue(MockResponse().setBody("{}"))
                val upload = next.loopbackUrl("/app/v1/uploads").toString()
                client.uploadDocument(upload, "fixture".toRequestBody("text/plain".toMediaType()))
                val uploaded = next.takeRequest()
                assertEquals("/app/v1/uploads", uploaded.path)
                assertEquals("Bearer $FAKE_TOKEN", uploaded.getHeader("Authorization"))
                assertEquals(1, old.requestCount)

                val restarted = SuperlineClient(checkNotNull(stored), { FAKE_TOKEN })
                next.enqueue(MockResponse().setBody(next.bootstrap()))
                val startup = InstallationEndpoint(restarted, builtIn) { error("Origin unchanged") }
                startup.activate(startup.bootstrap(selected.config.patient.id))
                assertEquals(replacement, restarted.apiBase)
                assertEquals("/app/v1/bootstrap", next.takeRequest().path)
            }
        }
    }

    @Test fun refusedAdvertisementKeepsTheCurrentOrigin() = runBlocking {
        localServer().use { old ->
            localServer().use { next ->
                val builtIn = old.loopbackUrl("/").toString()
                val replacement = next.loopbackUrl("/").toString()
                old.enqueue(MockResponse().setBody(old.bootstrap().dropLast(1) + ""","api_base":"$replacement"}"""))
                next.enqueue(MockResponse().setResponseCode(401))
                val client = SuperlineClient(builtIn, { FAKE_TOKEN })
                val endpoint = InstallationEndpoint(client, builtIn) { error("Unverified origin") }

                endpoint.activate(endpoint.bootstrap(null))
                assertEquals(builtIn, client.apiBase)
                assertEquals(1, next.requestCount)
            }
        }
    }

    @Test fun storedOriginFailureOnStartupFallsBackToBuiltIn() = runBlocking {
        localServer().use { old ->
            localServer().use { stored ->
                val builtIn = old.loopbackUrl("/").toString()
                val client = SuperlineClient(stored.loopbackUrl("/").toString(), { FAKE_TOKEN })
                val saves = mutableListOf<String>()
                val endpoint = InstallationEndpoint(client, builtIn, saves::add)
                stored.enqueue(MockResponse().setResponseCode(503))
                old.enqueue(MockResponse().setBody(old.bootstrap()))

                endpoint.activate(endpoint.bootstrap(null))
                assertEquals(builtIn, client.apiBase)
                assertEquals(listOf(builtIn), saves)
                assertEquals("Bearer $FAKE_TOKEN", old.takeRequest().getHeader("Authorization"))
            }
        }
    }
}
