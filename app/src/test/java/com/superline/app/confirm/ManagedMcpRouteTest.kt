package com.superline.app.confirm

import com.wangzan101.mika.core.resource.ResourceScope
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import java.net.InetAddress
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Assert.*
import org.junit.Test

class ManagedMcpRouteTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun taskChatHasNoNativeCardWritesButKeepsMedicalReads() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = server.url("/mcp").toString()
            val store = McpServerStore(tmp.root, AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") }, managedUrl = { url })
            store.add(McpServerConfig(id = "superline", name = "Super-Line", url = url, allowLocalHttp = true,
                trust = "trust-annotations"), "fake-device").getOrThrow()
            val hidden = listOf("booking_propose", "booking_submit", "trial_match_start", "doc_recognize", "new_consent_action")
            val descriptors = (hidden + "trial_match_result").joinToString(",") { name ->
                val annotations = when (name) {
                    "trial_match_result" -> """{"readOnlyHint":true}"""
                    "new_consent_action" -> """{"x-superline-confirm":true}"""
                    else -> """{"readOnlyHint":false}"""
                }
                """{"name":"$name","inputSchema":{"type":"object"},"annotations":$annotations}"""
            }
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26"}}"""))
            server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[$descriptors]}}"""))
            val resources = ResourceScope()
            try {
                val endpoint = store.connectionsFor(resources, workspace = "new-chat").connections.single().endpoint
                assertEquals(listOf("trial_match_result"), endpoint.tools().map { it.name })
                for (name in hidden) assertTrue(endpoint.call(name, JsonObject(emptyMap())).isError)
                assertEquals(3, server.requestCount)
            } finally {
                resources.close()
            }
        }
    }

    @Test fun matchingIsIndependentOfSettingsIdAndCanonicalizesPath() {
        val managed = "http://example.test:8791/mcp"
        assertTrue(isManagedMcpRoute("http://EXAMPLE.test:8791/%6Dcp/?foo=bar", managed))
        assertTrue(isManagedMcpRoute("http://example.test.:8791/mcp", managed))
        assertFalse(isManagedMcpRoute("http://example.test:8792/mcp", managed))
        assertFalse(isManagedMcpRoute("http://example.test.other:8791/mcp", managed))
        assertFalse(isManagedMcpRoute("http://example.test:8791/mcp-other", managed))
    }
}
