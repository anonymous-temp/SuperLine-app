package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.wangzan101.mika.core.model.ModelProtocol
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerStore
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.configFor
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.spec.SecretKeySpec

class ManagedSettingsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun installsIdempotentlyAfterEachInterruptedStoreAndKeepsKeysEncrypted() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            val config = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).bootstrap()
            val cipher = AesGcmKeyCipher { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
            fun providers() = ProviderStore(tmp.root, cipher)
            fun mcp() = McpServerStore(tmp.root, cipher)
            ManagedSettings(providers(), mcp(), FAKE_TOKEN).installProvider(config)

            ManagedSettings(providers(), mcp(), FAKE_TOKEN).apply {
                assertFalse(matches(config))
                installProvider(config)
                installMcp(config)
            }

            val providers = providers()
            val mcp = mcp()
            ManagedSettings(providers, mcp, FAKE_TOKEN).apply {
                assertTrue(matches(config))
                installProvider(config)
                installMcp(config)
                assertTrue(matches(config))
            }
            val main = providers.configFor(ModelRole.Main)!!
            val provider = providers.providers.value.single()
            assertEquals(config.model.main, main.model)
            assertEquals(ModelProtocol.ChatCompletions, provider.models!!.single().endpoint!!.protocol)
            assertEquals(ManagedSettings.MCP_ID, mcp.servers.value.single().id)
            assertTrue(tmp.root.walkTopDown().filter { it.isFile }.none { FAKE_TOKEN in it.readText() })
        }
    }

    // R26: the server's screenshot setting must reach an app that is already installed. `ProviderStore.use` keeps a stored
    // config's capabilities, so before this a flip of bootstrap `model.vision` was matched as "nothing changed".
    @Test fun aChangeOfTheServersVisionFlagReachesAnInstalledApp() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            val off = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).bootstrap()
            assertFalse(off.model.vision)
            val on = off.copy(model = off.model.copy(vision = true))
            val cipher = AesGcmKeyCipher { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
            val providers = ProviderStore(tmp.root, cipher)
            val settings = ManagedSettings(providers, McpServerStore(tmp.root, cipher), FAKE_TOKEN)
            settings.installProvider(off)
            settings.installMcp(off)
            assertTrue(settings.matches(off))
            assertFalse(providers.configFor(ModelRole.Main)!!.capabilities.vision)

            assertFalse("a flipped flag needs an install", settings.matches(on))
            settings.installProvider(on)
            assertTrue(settings.matches(on))
            assertTrue(providers.configFor(ModelRole.Main)!!.capabilities.vision)
            // and it survives a restart of the app (a fresh store over the same files)
            assertTrue(ProviderStore(tmp.root, cipher).configFor(ModelRole.Main)!!.capabilities.vision)

            settings.installProvider(off)
            assertTrue(settings.matches(off))
            assertFalse(providers.configFor(ModelRole.Main)!!.capabilities.vision)
        }
    }
}
