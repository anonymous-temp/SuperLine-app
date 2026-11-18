package com.superline.app.net

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.core.mcp.ConfirmGrant
import com.superline.core.mcp.ConfirmRun
import com.superline.core.mcp.withManagedInvocation
import com.superline.core.personal.PersonalOutboxTurn
import com.wangzan101.mika.core.action.Origin
import com.superline.core.personal.PersonalTurnPart
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import java.io.Closeable
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
            for ((status, body) in listOf(
                200 to "{}", 200 to "", 204 to "", 202 to "", 202 to "{}",
                202 to """{"accepted":false}""", 202 to """{"memory_unavailable":"true"}""",
                200 to """{"memory_unavailable":true}""",
            )) {
                server.enqueue(MockResponse().setResponseCode(status).setBody(body))
                assertTrue("HTTP $status without a 202 memory-unavailable flag must dequeue", client.submitTurn(turn))
            }
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"memory_unavailable":true}"""))
            assertFalse(client.submitTurn(turn))
            assertEquals(9, server.requestCount)
        }
    }

    @Test fun uncertainProtectedSubmissionChecksStatusWithoutReplayingItsBody() = runBlocking {
        for ((name, field, ref) in listOf(
            Triple("booking_submit", "proposal_id", "prop_0123456789ab"),
            Triple("trial_match_start", "trial_id", "trial-1"),
        )) localServer().use { server ->
            val url = server.loopbackUrl("/mcp").toString()
            val marker = "cfm_" + "X".repeat(32)
            var submissionsAtLookup = 0
            val store = McpServerStore(tmp.newFolder(), AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") },
                managedUrl = { url }, managedConfirm = { _, _ ->
                    ConfirmGrant.Approved(marker, checkSubmitted = {
                        submissionsAtLookup = server.requestCount - 3
                        true
                    })
                })
            val config = McpServerConfig(id = "superline", name = "Super-Line", url = url,
                allowLocalHttp = true, trust = "trust-annotations")
            store.add(config, FAKE_TOKEN).getOrThrow()
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26"}}"""))
            server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"$name","inputSchema":{"type":"object"},"annotations":{"x-superline-confirm":true}}]}}"""))
            val endpoint = checkNotNull(store.openManagedRead(config, FAKE_TOKEN))
            (endpoint as Closeable).use {
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
                server.enqueue(MockResponse().setResponseCode(503))
                val result = withManagedInvocation(ConfirmRun("run", "conversation"), Origin.Model(0)) {
                    endpoint.call(name, buildJsonObject { put(field, ref) })
                }
                assertTrue(result.text.contains("已经提交"))
                assertEquals(1, submissionsAtLookup)
                assertEquals(4, server.requestCount)
                repeat(3) { server.takeRequest() }
                assertTrue(server.takeRequest().body.readUtf8().contains(marker))
            }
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
