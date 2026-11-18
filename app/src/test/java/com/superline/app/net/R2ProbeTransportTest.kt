package com.superline.app.net

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.core.personal.PersonalOutboxTurn
import com.superline.core.personal.PersonalTurnPart
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import java.io.Closeable
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class R2ProbeTransportTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun completedTurnDoesNotRequireUndocumentedAcceptedFlag() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val turn = PersonalOutboxTurn("subject", "turn-r2-receipt", listOf(
                PersonalTurnPart("user", "早上好。", "2026-11-18T08:00:00+08:00")))
            server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
            assertTrue("Ordinary 2xx without an accepted field must dequeue", client.submitTurn(turn))
        }
    }

    // Exercise the shared managed RPC transport with a read and no consent credential.
    @Test fun managedRpcLeavesReplayToTheCaller() = runBlocking {
        localServer().use { server ->
            val url = server.loopbackUrl("/mcp").toString()
            val store = McpServerStore(tmp.root, AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") },
                managedUrl = { url })
            val config = McpServerConfig(id = "superline", name = "Super-Line", url = url,
                allowLocalHttp = true, trust = "trust-annotations")
            store.add(config, FAKE_TOKEN).getOrThrow()
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26"}}"""))
            server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"today","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}]}}"""))
            val endpoint = checkNotNull(store.openManagedRead(config, FAKE_TOKEN))
            try {
                val before = server.requestCount
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
                server.enqueue(MockResponse().setResponseCode(503))
                assertTrue(endpoint.call("today", JsonObject(emptyMap())).isError)
                assertEquals("HTTP requests for one endpoint.call", 1, server.requestCount - before)
            } finally {
                (endpoint as? Closeable)?.close()
            }
        }
    }
}
