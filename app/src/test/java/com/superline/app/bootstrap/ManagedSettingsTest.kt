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
}
