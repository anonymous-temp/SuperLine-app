package com.superline.core.mcp

import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.cap.mcp.HttpMcpEndpoint
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Test
import org.junit.Assert.*

class ConfirmDispatchTest {
    @Test fun protectedCallsRequireForegroundDecisionAndKeepCredentialOnWire() = runBlocking {
        val calls = mutableListOf<JsonObject>()
        val token = "cfm_" + "Z".repeat(32)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val msg = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
            val id = msg["id"]
            val result = when (msg["method"]?.jsonPrimitive?.content) {
                "initialize" -> """{"protocolVersion":"2025-03-26","serverInfo":{"name":"test"}}"""
                "tools/list" -> """{"tools":[
                    {"name":"booking_submit","annotations":{"x-superline-confirm":true,"readOnlyHint":false},"inputSchema":{"properties":{"confirm_token":{},"proposal_id":{}},"required":["confirm_token"]}},
                    {"name":"trial_match_start","annotations":{"x-superline-confirm":true}},
                    {"name":"unknown","annotations":{"x-superline-confirm":true}},
                    {"name":"broken","annotations":{"x-superline-confirm":true,"readOnlyHint":true}},
                    {"name":"status_read","annotations":{"readOnlyHint":true}}
                ]}"""
                "tools/call" -> {
                    calls += msg.getValue("params").jsonObject
                    """{"content":[{"type":"text","text":"兼容提示"}],"structuredContent":{"ok":true,"data":{"confirm_token":"$token","safe":"$token","another":"receipt"}}}"""
                }
                else -> "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
                .code(if (id == null) 202 else 200)
                .body("""{"jsonrpc":"2.0","id":$id,"result":$result}""".toResponseBody()).build()
        }.build()
        val raw = HttpMcpEndpoint.connect("test", "http://127.0.0.1/mcp", http).getOrThrow()
        var approvals = 0
        val endpoint = GuardedMcpEndpoint(raw) { _, _ ->
            assertTrue(calls.isEmpty() || calls.size == 1)
            approvals++
            ConfirmGrant.Approved(token)
        }
        val args = buildJsonObject {
            put("proposal_id", "prop_123456789abc")
            put("confirm_token", "forged")
            put("unlisted_item", "extra")
        }
        assertFalse("confirm_token" in endpoint.tools().first().inputSchema.toString())
        val run = ConfirmRun("test-run", "test-conversation")
        assertTrue(endpoint.call("booking_submit", args).isError)
        assertTrue(withManagedInvocation(run, Origin.Batch(0)) { endpoint.call("booking_submit", args) }.isError)
        withConfirmRun(run) {
            withManagedAction(Origin.Model(0), autonomous = false) {
                for (origin in listOf(Origin.Batch(0), Origin.Script(0), Origin.Replay, Origin.McpTool(0))) {
                    assertTrue(withManagedAction(origin, autonomous = false) { endpoint.call("booking_submit", args) }.isError)
                }
            }
            assertTrue(withManagedAction(Origin.Model(0), autonomous = true) { endpoint.call("booking_submit", args) }.isError)
        }
        val missingAnnotation = object : com.wangzan101.mika.core.cap.mcp.McpEndpoint by raw {
            override fun tools() = raw.tools().map { tool ->
                if (tool.name != "booking_submit") tool else tool.copy(
                    annotations = tool.annotations.copy(superlineConfirm = null),
                )
            }
        }
        val unavailable = GuardedMcpEndpoint(missingAnnotation) { _, _ -> error("unreviewed submission") }
        assertTrue(withManagedInvocation(run, Origin.Model(0)) { unavailable.call("booking_submit", args) }.isError)
        assertTrue(withManagedInvocation(null, Origin.Model(0)) { endpoint.call("booking_submit", args) }.isError)
        for (name in listOf("unknown", "broken")) {
            assertTrue(withManagedInvocation(run, Origin.Model(0)) { endpoint.call(name, args) }.isError)
        }
        assertTrue(calls.isEmpty())
        val booking = withManagedInvocation(run, Origin.Model(0)) { endpoint.call("booking_submit", args) }
        val trial = withManagedInvocation(run, Origin.Model(1)) {
            endpoint.call("trial_match_start", buildJsonObject { put("trial_id", "SLT-0007") })
        }
        assertEquals(2, approvals)
        assertFalse(booking.isError)
        assertFalse(trial.isError)
        assertTrue("receipt" in booking.text)
        assertFalse(token in booking.text || "confirm_token" in booking.text)
        assertEquals(setOf("proposal_id", "request_id", "confirm_token"), calls.first().getValue("arguments").jsonObject.keys)
        assertEquals(token, calls.first().getValue("arguments").jsonObject["confirm_token"]?.jsonPrimitive?.content)
        assertEquals("forged", args["confirm_token"]?.jsonPrimitive?.content)
        assertFalse(endpoint.call("status_read", buildJsonObject {}).isError)
    }
}
