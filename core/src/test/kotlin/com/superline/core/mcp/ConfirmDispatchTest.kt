package com.superline.core.mcp

import com.wangzan101.mika.core.action.*
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.cap.mcp.*
import com.wangzan101.mika.core.guard.OperationGuards
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSink
import com.wangzan101.mika.core.tool.FakeScreen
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
        assertTrue(parseObject(trial.text)?.wireString("say").orEmpty().contains("已经确认过了，不要再让他确认"))
        assertTrue("receipt" in booking.text)
        assertFalse(token in booking.text || "confirm_token" in booking.text)
        assertEquals(setOf("proposal_id", "request_id", "confirm_token"), calls.first().getValue("arguments").jsonObject.keys)
        assertEquals(token, calls.first().getValue("arguments").jsonObject["confirm_token"]?.jsonPrimitive?.content)
        assertEquals("forged", args["confirm_token"]?.jsonPrimitive?.content)
        val refusedTrial = GuardedMcpEndpoint(raw) { _, _ -> ConfirmGrant.Declined }
        val declined = withManagedInvocation(run, Origin.Model(2)) {
            refusedTrial.call("trial_match_start", buildJsonObject { put("trial_id", "SLT-0007") })
        }
        assertTrue(declined.isError)
        assertEquals(
            "周叔在确认卡上点了“不同意”，什么都没有提交。请用一句话回应他（例如“好，那先不核对了”），不要追问原因，不要重复方案，不要再次发起。",
            declined.text,
        )
        assertEquals(2, calls.size)
        assertFalse(endpoint.call("status_read", buildJsonObject {}).isError)
    }

    @Test fun t9CurrentTrialSkipsConsentAndForcedSubmissionCarriesForceAfterOneApproval() = runBlocking {
        val id = "NCT06723665"
        val calls = mutableListOf<JsonObject>()
        var current = true
        var approvals = 0
        val raw = object : McpEndpoint {
            override val serverId = "superline"
            override fun tools() = listOf(mcpToolDescriptor(parseObject("""
                {"name":"trial_match_start","annotations":{"x-superline-confirm":true},
                 "inputSchema":{"type":"object","properties":{"trial_id":{},"force":{"type":"boolean"}}}}
            """)!!))
            override suspend fun call(name: String, arguments: JsonObject): McpResult {
                calls += arguments
                val status = when {
                    "confirm_token" in arguments -> "queued"
                    current && arguments["force"] != JsonPrimitive(true) -> "already_current"
                    else -> "awaiting_confirmation"
                }
                return McpResult("", structuredContent = parseObject("""{"ok":true,"data":{"trial_id":"$id","status":"$status"}}"""))
            }
        }
        val gate = GuardedMcpEndpoint(raw) { _, _ ->
            approvals++
            ConfirmGrant.Approved("cfm_" + "Z".repeat(32))
        }
        val trial = buildJsonObject { put("trial_id", id) }
        suspend fun start(args: JsonObject) = withManagedInvocation(ConfirmRun("run", "personal"), Origin.Model(0)) {
            gate.call("trial_match_start", args)
        }
        assertTrue("already_current" in start(trial).text)
        assertEquals(0, approvals)
        assertEquals(setOf("trial_id", "request_id"), calls.single().keys)
        assertTrue("queued" in start(JsonObject(trial + ("force" to JsonPrimitive(true)))).text)
        assertEquals(1, approvals)
        assertEquals(JsonPrimitive(true), calls[1]["force"])
        assertFalse("confirm_token" in calls[1])
        assertEquals(JsonPrimitive(true), calls.last()["force"])
        assertTrue("confirm_token" in calls.last())
        current = false
        assertTrue("queued" in start(trial).text)
        assertEquals(2, approvals)
        assertEquals(5, calls.size)
        assertFalse("force" in calls.last())
        assertFalse("confirm_token" in calls[3])
        assertTrue("confirm_token" in calls[4])
    }

    @Test fun generatedCredentialNeverReachesTaskEventsOrLongResultStore() = runBlocking {
        val token = "cfm_" + "R".repeat(32)
        val received = mutableListOf<JsonObject>()
        val raw = object : McpEndpoint {
            override val serverId = "test"
            override fun tools() = listOf(mcpToolDescriptor(parseObject("""
                {"name":"booking_submit","annotations":{"x-superline-confirm":true,"destructiveHint":true},
                 "inputSchema":{"type":"object","properties":{"proposal_id":{"type":"string"},
                   "request_id":{"type":"string"},"confirm_token":{"type":"string"}},
                   "required":["proposal_id","confirm_token","request_id"]}}
            """)!!))
            override suspend fun call(name: String, arguments: JsonObject): McpResult {
                received.add(arguments)
                return McpResult("""{"ok":true,"data":{"confirm_token":"$token","receipt":"$token ${"x".repeat(500)}"}}""")
            }
        }
        val resultStore = mutableListOf<String>()
        val guarded = GuardedMcpEndpoint(raw) { _, _ -> ConfirmGrant.Approved(token, "confirm-fixed-123") }
        val dispatcher = toolDispatcher(FakeScreen(), mcpServers = listOf(
            McpConnection(guarded, resultStore = McpResultStore { _, _, result ->
                resultStore.add(result)
                "receipt.json"
            }, previewChars = 128),
        ))
        val events = mutableListOf<RunEvent>()
        val executor = ActionExecutor(dispatcher, OperationGuards(), null, {}, ActionRecorder(object : RunSink {
            override fun event(e: RunEvent) { events.add(e) }
        }))
        val tool = "mcp_test__booking_submit"
        val schema = dispatcher.definitions().single { it.name == tool }.parametersJsonSchema
        assertFalse("confirm_token" in schema || "request_id" in schema)
        val outcome = withConfirmRun(ConfirmRun("run", "conversation")) {
            executor.run(Part.ToolCall("call", tool, """{"proposal_id":"prop_123456789abc"}"""), Origin.Model(1))
        }
        assertTrue(outcome is ActionOutcome.Ran)
        assertEquals(JsonPrimitive(true), (outcome as ActionOutcome.Ran).exec.content["ok"])
        assertEquals(token, received.single().wireString("confirm_token"))
        assertEquals("confirm-fixed-123", received.single().wireString("request_id"))
        assertFalse(token in resultStore.single() || "confirm_token" in resultStore.single())
        val recorded = events.filterIsInstance<RunEvent.ToolResult>().single().resultJson
        assertTrue(recorded.contains("receipt.json"))
        assertFalse(token in recorded || "confirm_token" in recorded)
    }

}
