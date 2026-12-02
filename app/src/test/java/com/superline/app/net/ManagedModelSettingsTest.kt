package com.superline.app.net

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.bootstrap
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.wangzan101.mika.core.agent.ContextLimits
import com.wangzan101.mika.settings.ProviderPresets
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class ManagedModelSettingsTest {
    // R18: the managed DeepSeek model takes Mika's own DeepSeek preset, not a second constant.
    @Test fun theManagedModelHasTheDeepSeekPresetsMillionTokenWindow() {
        val preset = ProviderPresets.all.single { it.label == "DeepSeek" }.capabilities
        assertEquals(preset, SuperlineClient.modelCapabilities)
        assertEquals(1_000_000, SuperlineClient.modelCapabilities.contextTokens)
        assertTrue(SuperlineClient.modelCapabilities.toolCalls)
        // Compaction then starts where stock Mika starts it for a 1M window, far past one phone page.
        val limits = ContextLimits.of(SuperlineClient.modelCapabilities.contextTokens)
        assertEquals(980_000, limits.usable)
        assertEquals(967_000, limits.trigger)
    }

    // R24: the server says whether an installation sends screenshots; nothing else about the model changes with it.
    @Test fun theServersVisionFlagOnlyChangesWhetherImagesAreSent() {
        assertEquals(SuperlineClient.modelCapabilities, SuperlineClient.capabilitiesFor(false))
        assertFalse(SuperlineClient.modelCapabilities.vision)
        val seeing = SuperlineClient.capabilitiesFor(true)
        assertTrue(seeing.vision)
        assertEquals(SuperlineClient.modelCapabilities, seeing.copy(vision = false))
        // A long task's history alone passed the old 2 MB request cap; the server takes 16 MiB.
        assertTrue(SuperlineClient.MAX_MODEL_REQUEST_BYTES in 8_000_000L..16L * 1024 * 1024)
    }

    // R18: any server-issued id of the documented format works; no range is hard-coded in the app.
    @Test fun anyPatientIdOfTheFormatIsAccepted() = runBlocking {
        for (id in listOf("P000001", "P388801", "P400001", "P999999")) {
            localServer().use { server ->
                server.enqueue(MockResponse().setBody(server.bootstrap(patient = id)))
                assertEquals(id, SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).bootstrap().patient.id)
            }
        }
        for (id in listOf("P12345", "X000001", "P0000011")) {
            localServer().use { server ->
                server.enqueue(MockResponse().setBody(server.bootstrap(patient = id)))
                assertTrue(id, runCatching { SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).bootstrap() }.isFailure)
            }
        }
    }
}
