package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.proactive.ProactiveCall
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerStore
import com.wangzan101.mika.settings.ProbeResult
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.settings.mainFallbackChain
import com.wangzan101.mika.settings.modelFor
import com.wangzan101.mika.settings.proactiveTarget
import com.wangzan101.mika.settings.proactiveTargeted
import com.wangzan101.mika.settings.probe
import com.wangzan101.mika.settings.providerKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class R2ProbeModelRoutingTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun managedInstallPinsAuxiliaryModelSelection() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val cfg = client.bootstrap()
            server.takeRequest()
            var ready: BootstrapConfig? = cfg
            val cipher = AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") }
            lateinit var providers: ProviderStore
            val managed = ManagedModelFactory(client, { ready }, FAKE_TOKEN) { providers.providerKey(ManagedSettings.PROVIDER_ID) }
            providers = ProviderStore(tmp.root, cipher,
                modelFactory = { _, _, _, _ -> error("Unmanaged provider selected") },
                managedModel = managed::connect)
            val prior = providers.connect("Prior", ProviderConfig.Kind.OpenAiCompat, "https://prior.invalid/v1",
                null, listOf(ListedModel("small")))
            assertTrue(providers.use(ModelRole.Light, prior.id, "small", SuperlineClient.modelCapabilities))
            val settings = ManagedSettings(providers, McpServerStore(tmp.root, cipher), FAKE_TOKEN)
            settings.installProvider(cfg)
            settings.installMcp(cfg)
            assertTrue(settings.matches(cfg))
            assertEquals(ManagedSettings.PROVIDER_ID, providers.proactiveTarget()?.providerId)
            val notification = checkNotNull(providers.proactiveTargeted(ProactiveCall.Triage))
            assertEquals(providers.proactiveTarget(), notification.target)
            for (model in listOf(notification.model, providers.modelFor(ModelRole.Light), providers.modelFor(ModelRole.Main))) {
                server.enqueue(MockResponse().setResponseCode(503))
                assertTrue(runCatching {
                    checkNotNull(model).complete("测试", emptyList(), emptyList())
                }.exceptionOrNull() is ModelError)
                val request = server.takeRequest()
                assertEquals("/v1/chat/completions", request.path)
                assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
            }
            assertEquals(4, server.requestCount)
            ready = null
            assertNull(providers.proactiveTarget())
            assertNull(providers.proactiveTargeted(ProactiveCall.Triage))
            assertNull(providers.modelFor(ModelRole.Light))
            assertNull(providers.modelFor(ModelRole.Main))
            assertTrue(providers.probe(
                ProviderConfig.Kind.OpenAiCompat, "https://prior.invalid/v1", null, null,
                "small", null, SuperlineClient.modelCapabilities,
            ) is ProbeResult.Failed)
            assertTrue(providers.mainFallbackChain().first.isEmpty())
            assertEquals(4, server.requestCount)
        }
    }
}
