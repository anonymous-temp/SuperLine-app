package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerStore
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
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
            val cfg = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).bootstrap()
            val cipher = AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") }
            val providers = ProviderStore(tmp.root, cipher)
            val prior = providers.connect("Prior", ProviderConfig.Kind.OpenAiCompat, "https://prior.invalid/v1",
                null, listOf(ListedModel("small")))
            assertTrue(providers.use(ModelRole.Light, prior.id, "small", SuperlineClient.modelCapabilities))
            val settings = ManagedSettings(providers, McpServerStore(tmp.root, cipher), FAKE_TOKEN)
            settings.installProvider(cfg)
            settings.installMcp(cfg)
            assertTrue(settings.matches(cfg))
            // Inspect the target chosen by the notification assistant, without creating a model or sending text.
            assertEquals(ManagedSettings.PROVIDER_ID, providers.proactiveTarget()?.providerId)
        }
    }
}
