package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

internal const val FAKE_TOKEN = "fake-device-token"
internal fun MockWebServer.bootstrap(patient: String = "P000043", main: String = "deepseek-flash") = """
    {"patient":{"id":"$patient","alias":"周叔"},
     "assistant":{"name":"小茵","persona_prompt":"好好听他说话"},
     "model":{"base_url":"${url("/v1")}","api_key":"$FAKE_TOKEN","main":"$main","options":[]},
     "mcp":{"url":"${url("/mcp")}","bearer":"$FAKE_TOKEN","allow_lan_http":true,"trust_readonly":true},
     "pages":{"trajectory":"/m/trajectory","memory":"/m/memory","foryou":"/m/foryou"},
     "today":"2026-11-18","server_time":"2026-11-18T08:00:00+08:00"}
""".trimIndent()

class BootstrapCoordinatorTest {
    private class Settings : BootstrapSettings {
        var record: BootstrapRecord? = null
        var writes = 0
        var interrupt = false
        override fun load() = record
        override fun matches(config: BootstrapConfig) = record?.config == config
        override fun install(config: BootstrapConfig, previous: BootstrapConfig?) {
            writes++
            check(!interrupt)
        }
        override fun save(record: BootstrapRecord) { this.record = record }
    }

    @Test fun concurrentAndRepeatedLaunchesShareOneInstallation() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            val settings = Settings()
            val client = SuperlineClient(server.url("/").toString(), { FAKE_TOKEN })
            val coordinator = BootstrapCoordinator(client, settings, "scope")
            assertTrue(List(4) { async { coordinator.ensureReady() } }.awaitAll().all { it is BootstrapState.Ready })
            assertTrue(BootstrapCoordinator(client, settings, "scope").ensureReady() is BootstrapState.Ready)
            assertEquals(1, settings.writes)
            assertEquals(1, server.requestCount)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/app/v1/bootstrap", request.path)
            assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
        }
    }

    @Test fun failedInstallationKeepsPatientPinAndRepairsOnRestart() = runBlocking {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse().setBody(server.bootstrap())) }
            val settings = Settings().apply { interrupt = true }
            val client = SuperlineClient(server.url("/").toString(), { FAKE_TOKEN })
            assertTrue(BootstrapCoordinator(client, settings, "scope").ensureReady() is BootstrapState.Failed)
            assertEquals("P000043", settings.record?.config?.patient?.id)
            assertFalse(settings.record!!.complete)
            settings.interrupt = false
            assertTrue(BootstrapCoordinator(client, settings, "scope").ensureReady() is BootstrapState.Ready)
        }
    }

    @Test fun unauthorizedRedirectEmptyModelWrongOriginAndPatientChangeFailClosed() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { other ->
                val settings = Settings()
                val client = SuperlineClient(server.url("/").toString(), { FAKE_TOKEN })
                val coordinator = BootstrapCoordinator(client, settings, "scope")
                server.enqueue(MockResponse().setResponseCode(401))
                server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/steal")))
                server.enqueue(MockResponse().setBody(server.bootstrap(main = "")))
                server.enqueue(MockResponse().setBody(server.bootstrap().replace(server.url("/v1").toString(), other.url("/v1").toString())))
                repeat(4) { assertTrue(coordinator.ensureReady() is BootstrapState.Failed) }
                assertNull(settings.record)
                assertEquals(0, other.requestCount)
                server.enqueue(MockResponse().setBody(server.bootstrap()))
                assertTrue(coordinator.ensureReady() is BootstrapState.Ready)
                server.enqueue(MockResponse().setBody(server.bootstrap(patient = "P000044")))
                val moved = BootstrapCoordinator(client, settings, "new-scope").ensureReady()
                assertEquals(BootstrapFailure.PatientChanged, (moved as BootstrapState.Failed).reason)
                assertEquals("P000043", settings.record?.config?.patient?.id)
            }
        }
    }
}
