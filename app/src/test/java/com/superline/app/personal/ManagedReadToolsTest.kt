package com.superline.app.personal

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ManagedReadToolsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun authenticatedReadRejectsChangedCatalogueAndDisabledConnection() = runBlocking {
        localServer().use { server ->
            val url = server.loopbackUrl("/mcp").toString()
            val calls = mutableListOf<RecordedRequest>()
            var initializations = 0
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    assertEquals("/mcp", request.path)
                    assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
                    val body = Json.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
                    val result = when (body.getValue("method").jsonPrimitive.content) {
                        "initialize" -> { initializations++; """{"protocolVersion":"2025-03-26"}""" }
                        "notifications/initialized" -> return MockResponse().setResponseCode(202)
                        "tools/list" -> """{"tools":[{"name":"sched_constraints","description":"日期查询","inputSchema":{"type":"object","properties":{"services":{"type":"array","items":{"type":"string"}}}},"annotations":{"readOnlyHint":${initializations == 1}}}]}"""
                        "tools/call" -> {
                            calls += request
                            return MockResponse().setResponseCode(404)
                        }
                        else -> error("Unexpected method")
                    }
                    return MockResponse().setBody("""{"jsonrpc":"2.0","id":${body["id"]},"result":$result}""")
                }
            }
            var medical = true
            val store = McpServerStore(tmp.root, AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") },
                managedUrl = { url }, managedLayerEnabled = { medical })
            val cfg = McpServerConfig(id = "superline", name = "Super-Line", url = url, allowLocalHttp = true,
                trust = "trust-annotations")
            store.add(cfg, FAKE_TOKEN).getOrThrow()
            // The socket dispatcher and session idle deadline both run on wall time.
            val adapterScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val adapter = ManagedReadTools(adapterScope, store, { url }, FAKE_TOKEN) { true }
                val turn = adapter.snapshot()
                assertEquals(listOf("sched_constraints"), turn.specs.map { it.name })
                assertTrue(turn.call(Part.ToolCall("a", "sched_constraints", """{"services":["lab","inject"]}""")).isError)
                assertEquals("Dispatch count after $initializations initializations", 1, calls.size)
                val sent = Json.parseToJsonElement(calls.single().body.clone().readUtf8()).jsonObject
                    .getValue("params").jsonObject
                assertEquals("sched_constraints", sent.getValue("name").jsonPrimitive.content)
                assertEquals("""["lab","inject"]""", sent.getValue("arguments").jsonObject["services"].toString())
                assertEquals(2, initializations)
                // Disabling the layer rejects cached personal calls, task connections, and settings probes.
                medical = false
                val requests = server.requestCount
                assertTrue(adapter.snapshot().specs.isEmpty())
                assertTrue(store.connections().connections.isEmpty())
                assertTrue(store.test(cfg).isFailure)
                assertTrue(turn.call(Part.ToolCall("off", "sched_constraints", "{}")).isError)
                assertEquals(requests, server.requestCount)
                medical = true
                store.update(cfg.copy(enabled = false)).getOrThrow()
                assertTrue(adapter.snapshot().specs.isEmpty())
                assertTrue(turn.call(Part.ToolCall("b", "sched_constraints", "{}")).isError)
                assertEquals(1, calls.size)
            } finally {
                adapterScope.cancel()
            }
        }
    }
}
