package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

internal fun localServer(): MockWebServer = MockWebServer().apply {
    start(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0)
}

internal fun MockWebServer.loopbackUrl(path: String): HttpUrl =
    url(path).newBuilder().host("127.0.0.1").build()

internal const val FAKE_TOKEN = "fake-device-token"
internal fun MockWebServer.bootstrap(
    patient: String = "P000043",
    main: String = "deepseek-flash",
    greeting: String? = null,
) = """
    {"patient":{"id":"$patient","alias":"周叔"},
     "assistant":{"name":"小茵","persona_prompt":"好好听他说话"${greeting?.let { ",\"greeting\":${JsonPrimitive(it)}" }.orEmpty()}},
     "model":{"base_url":"${loopbackUrl("/v1")}","api_key":"$FAKE_TOKEN","main":"$main","options":[]},
     "mcp":{"url":"${loopbackUrl("/mcp")}","bearer":"$FAKE_TOKEN","allow_lan_http":true,"trust_readonly":true},
     "pages":{"trajectory":"/m/trajectory","memory":"/m/memory","foryou":"/m/foryou"},
     "today":"2026-11-18","server_time":"2026-11-18T08:00:00+08:00"}
""".trimIndent()

class BootstrapCoordinatorTest {
    private val fallbackGreeting = "周叔，我是小茵。记打卡和化验、约检查、记住您的习惯、看看适合您的新进展，都可以跟我说。"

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

    @Test fun r5CachedTransientFailureRetriesAfterFiveSeconds() = runBlocking {
        localServer().use { server ->
            var now = 0L
            val coordinator = BootstrapCoordinator(SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }),
                Settings(), "scope", nowMs = { now })
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            coordinator.ensureReady()
            now += 600_000
            server.enqueue(MockResponse().setResponseCode(503))
            val first = coordinator.periodicCheck() as BootstrapState.Ready
            assertTrue(first.offline)
            assertFalse(first.showOfflineNotice)
            assertEquals(5_000L, coordinator.untilPeriodicCheck())
            repeat(3) { assertFalse((coordinator.beforeSend() as BootstrapState.Ready).showOfflineNotice) }
            now += 5_000
            server.enqueue(MockResponse().setResponseCode(502))
            assertTrue((coordinator.periodicCheck() as BootstrapState.Ready).showOfflineNotice)
            now += 5_000
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            assertFalse((coordinator.beforeSend() as BootstrapState.Ready).offline)
            now += 600_000
            server.enqueue(MockResponse().setResponseCode(504))
            assertFalse((coordinator.periodicCheck() as BootstrapState.Ready).showOfflineNotice)
            now += 5_000
            server.enqueue(MockResponse().setResponseCode(403))
            assertEquals(BootstrapState.Failed(BootstrapFailure.Unauthorized), coordinator.periodicCheck())
        }
    }

    @Test fun bootstrapGreetingIsTrimmedAndSurvivesReloadingTheSavedRecord() = runBlocking {
        val config = fetchBootstrap(" \n周叔，您好！\t ")
        val record = BootstrapRecord("scope", config, complete = true)
        val restored = Json.decodeFromString<BootstrapRecord>(Json.encodeToString(BootstrapRecord.serializer(), record))

        assertEquals("周叔，您好！", config.openingGreeting())
        assertEquals("周叔，您好！", restored.config.openingGreeting())
    }

    @Test fun missingBootstrapGreetingUsesLocalFallback() = runBlocking {
        val config = fetchBootstrap()
        assertNull(config.assistant.greeting)
        assertEquals(fallbackGreeting, config.openingGreeting())
        val oldAssistant = Json.decodeFromString<BootstrapConfig.Assistant>("""{"personaPrompt":"好好听他说话"}""")
        assertEquals(fallbackGreeting, config.copy(assistant = oldAssistant).openingGreeting())
    }

    @Test fun emptyBootstrapGreetingUsesLocalFallback() = runBlocking {
        assertEquals(fallbackGreeting, fetchBootstrap("").openingGreeting())
        assertEquals(fallbackGreeting, fetchBootstrap(" \n\t ").openingGreeting())
    }

    @Test fun longBootstrapGreetingIsCappedWithoutSplittingUnicodeCharacters() = runBlocking {
        val expected = "您".repeat(199) + "🙂"
        val config = fetchBootstrap(" ${expected}好 ")
        assertEquals(expected, config.assistant.greeting)
        assertEquals(expected, config.openingGreeting())
    }

    private suspend fun fetchBootstrap(greeting: String? = null): BootstrapConfig = localServer().use { server ->
        server.enqueue(MockResponse().setBody(server.bootstrap(greeting = greeting)))
        SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).bootstrap()
    }

    @Test fun concurrentAndRepeatedLaunchesShareOneInstallation() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            val settings = Settings()
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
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

    @Test fun residentRefreshRetainsLabelledOfflineConfigThenDisablesAndInvalidatesTheSession() = runBlocking {
        localServer().use { server ->
            val layer = MedicalLayerState(true, true) { true }
            var now = 0L
            val coordinator = BootstrapCoordinator(SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }),
                Settings(), "scope", layer::provision, onUnavailable = { layer.provision(null) }, nowMs = { now })
            val enabled = server.bootstrap().dropLast(1) + ""","medical_layer":{"enabled":true}}"""
            server.enqueue(MockResponse().setBody(enabled))
            assertTrue(coordinator.ensureReady() is BootstrapState.Ready)
            val session = checkNotNull(layer.session())
            assertTrue(layer.isCurrent(session))
            coordinator.revalidate(maxAgeMs = 600_000)
            assertEquals(1, server.requestCount)

            now += 600_000
            server.enqueue(MockResponse().setResponseCode(503))
            assertTrue((coordinator.revalidate(600_000) as BootstrapState.Ready).offline)
            assertTrue(layer.isCurrent(session))

            now += 600_000
            server.enqueue(MockResponse().setBody(enabled.replace(""""enabled":true""", """"enabled":false""")))
            assertFalse((coordinator.revalidate(600_000) as BootstrapState.Ready).offline)
            assertFalse(layer.enabled.value)
            assertFalse(layer.isCurrent(session))
            assertNull(layer.session())
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun t8BootstrapSampleRecoversOnlineAndCoalescesResidentAndSendChecks() = runBlocking {
        localServer().use { server ->
            val sample = javaClass.getResource("/superline/bootstrap-t8.json")!!.readText()
                .replace("https://85.189.66.192", server.loopbackUrl("/").toString().trimEnd('/'))
                .replace("<redacted>", FAKE_TOKEN)
            var now = 0L
            val coordinator = BootstrapCoordinator(SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }),
                Settings(), "scope", nowMs = { now })
            server.enqueue(MockResponse().setBody(sample))
            val first = coordinator.ensureReady() as BootstrapState.Ready
            assertFalse(first.offline)
            assertEquals(5, first.config.medicalLayer?.skills?.size)
            now += 600_000
            server.enqueue(MockResponse().setResponseCode(503))
            assertTrue((coordinator.periodicCheck() as BootstrapState.Ready).offline)
            repeat(20) { coordinator.ensureReady() }
            now += 4_999
            assertTrue((coordinator.beforeSend() as BootstrapState.Ready).offline)
            assertEquals(2, server.requestCount)
            now++
            server.enqueue(MockResponse().setBody(sample))
            assertTrue(List(4) { async { coordinator.beforeSend() } }.awaitAll().all {
                it is BootstrapState.Ready && !it.offline
            })
            assertEquals(600_000L, coordinator.untilPeriodicCheck())
            now += 599_999
            coordinator.periodicCheck()
            assertEquals(3, server.requestCount)
            assertEquals(1L, coordinator.untilPeriodicCheck())
            now++
            val fullSkill = sample.replace("## 使用时机", "术后随访".repeat(6_000) + "## 使用时机")
            assertTrue(fullSkill.toByteArray().size > 256 * 1024)
            server.enqueue(MockResponse().setBody(fullSkill))
            assertFalse((coordinator.periodicCheck() as BootstrapState.Ready).offline)
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun t9SendsAtNineToTwentySecondsReuseSuccessThroughSixtySeconds() = runBlocking {
        localServer().use { server ->
            var now = 0L
            val settings = Settings()
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val coordinator = BootstrapCoordinator(client, settings, "scope", nowMs = { now })
            repeat(4) { server.enqueue(MockResponse().setBody(server.bootstrap())) }
            coordinator.ensureReady()
            for (at in listOf(9_000L, 20_000L, 40_000L, 60_000L)) {
                now = at
                coordinator.beforeSend()
                assertEquals(1, server.requestCount)
            }
            now++
            List(4) { async { coordinator.beforeSend() } }.awaitAll()
            assertEquals(2, server.requestCount)
            now += 599_999
            coordinator.periodicCheck()
            assertEquals(2, server.requestCount)
            now++
            coordinator.periodicCheck()
            coordinator.beforeSend()
            assertEquals(3, server.requestCount)
            val restarted = BootstrapCoordinator(client, settings, "scope", nowMs = { now })
            restarted.ensureReady()
            restarted.beforeSend()
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun failedInstallationKeepsPatientPinAndRepairsOnRestart() = runBlocking {
        localServer().use { server ->
            repeat(2) { server.enqueue(MockResponse().setBody(server.bootstrap())) }
            val settings = Settings().apply { interrupt = true }
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            assertTrue(BootstrapCoordinator(client, settings, "scope").ensureReady() is BootstrapState.Failed)
            assertEquals("P000043", settings.record?.config?.patient?.id)
            assertFalse(settings.record!!.complete)
            settings.interrupt = false
            assertTrue(BootstrapCoordinator(client, settings, "scope").ensureReady() is BootstrapState.Ready)
        }
    }

    @Test fun unauthorizedRedirectEmptyModelWrongOriginAndPatientChangeFailClosed() = runBlocking {
        localServer().use { server ->
            localServer().use { other ->
                val settings = Settings()
                val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
                val coordinator = BootstrapCoordinator(client, settings, "scope")
                server.enqueue(MockResponse().setResponseCode(401))
                server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.loopbackUrl("/steal")))
                server.enqueue(MockResponse().setBody(server.bootstrap(main = "")))
                server.enqueue(MockResponse().setBody(server.bootstrap().replace(server.loopbackUrl("/v1").toString(), other.loopbackUrl("/v1").toString())))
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
