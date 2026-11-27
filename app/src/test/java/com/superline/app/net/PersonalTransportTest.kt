package com.superline.app.net

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.bootstrap
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class PersonalTransportTest {
    @Test fun managedDailyBudgetMapsFromBothModelTransportsWithoutRetry() = runBlocking {
        localServer().use { server ->
            val model = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).model("deepseek-flash")
            val notice = "今天的使用额度已用完，明天会自动恢复。"
            val exhausted = """{"error":{"code":"daily_budget_exhausted","message":"$notice","detail":"private trace"}}"""
            repeat(2) { server.enqueue(MockResponse().setResponseCode(429).setBody(exhausted)) }
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":"busy","message":"private trace"}}"""))

            val streamed = runCatching { model.completeStreaming("test", emptyList(), emptyList()) {} }.exceptionOrNull()
            val task = runCatching { model.complete("test", emptyList(), emptyList()) }.exceptionOrNull()
            val busy = runCatching { model.complete("test", emptyList(), emptyList()) }.exceptionOrNull()
            assertEquals(notice, (streamed as? ModelError.ManagedDailyBudgetExhausted)?.userMessage)
            assertEquals(notice, (task as? ModelError.ManagedDailyBudgetExhausted)?.userMessage)
            assertTrue(busy is ModelError.RateLimited)
            assertEquals(3, server.requestCount)
            assertNull(managedDailyBudget(400, exhausted))
        }
    }

    @Test fun chatAndTaskReuseConnectionAndLeaveThinkingToTheProvider() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            for (personal in listOf(true, false)) {
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                    """{"choices":[{"message":{"role":"assistant","content":"好"},"finish_reason":"stop"}]}"""))
                val model = client.model("deepseek-flash")
                if (personal) model.completeStreaming("你好", emptyList(), emptyList()) {} else model.complete("任务", emptyList(), emptyList())
                val request = server.takeRequest()
                val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                assertEquals(if (personal) 0 else 1, request.sequenceNumber)
                assertEquals(JsonPrimitive(personal), body["stream"])
                // Mika's DeepSeek default: no thinking override, the provider's own default applies to chat and tasks.
                assertFalse("thinking" in body)
            }
        }
    }

    @Test fun requiredToolStepReachesTheProxyWithTheSameProtection() = runBlocking {
        localServer().use { server ->
            val model = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).model("deepseek-flash")
            val tools = listOf(ToolSpec("no_action", "Mika 不需要再调用工具", """{"type":"object","properties":{}}"""))
            val called = """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"no_action","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(called))
            val reply = model.completeWithRequiredTool("你是 Mika", emptyList(), tools)
            assertTrue(reply.parts.contains(Part.ToolCall("c1", "no_action", "{}")))
            val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(JsonPrimitive("required"), body["tool_choice"])
            assertFalse("thinking" in body)
            // The product name replaces the upstream one here as on every other call.
            assertFalse("Mika" in body.toString())
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(called))
            model.complete("你是 Mika", emptyList(), tools)
            assertFalse("tool_choice" in Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject)
        }
    }

    @Test fun interruptedPersonalStreamResetsPreviewAndDiscardsPartialTools() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val cut = """{"choices":[{"delta":{"content":"查询中","tool_calls":[{"index":0,"id":"unfinished","function":{"name":"today","arguments":"{}"}}]}}]}"""
            val done = """{"choices":[{"delta":{"content":"已恢复。"},"finish_reason":"stop"}]}"""
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: $cut\n\n"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: $done\n\ndata: [DONE]\n\n"))

            val previews = mutableListOf<String>()
            val reply = client.model("deepseek-flash")
                .completeStreaming("你好", emptyList(), listOf(ToolSpec("today", "查日期", "{}"))) { previews += it }
            assertEquals(listOf("查询中", "", "已恢复。"), previews)
            assertEquals(listOf(Part.Text("已恢复。")), reply.parts)
            assertEquals(2, server.requestCount)
            assertEquals(server.takeRequest().body.readUtf8(), server.takeRequest().body.readUtf8())
        }
    }

    @Test fun authenticatedSnapshotAndBootstrapV2() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            server.enqueue(MockResponse().setBody(server.bootstrap().replaceFirst("{",
                """{"clock":{"today":"2026-11-20","server_time":"2026-11-20T10:00:00+08:00"},
                    "voice":{"finish_timeout_s":30},"documents":{"upload_url":"${server.loopbackUrl("/app/v1/uploads")}"},
                    "medical_layer":{"enabled":false,"persona":"医学人设","quick_actions":[],"snapshot_url":"${server.loopbackUrl("/app/v1/snapshot")}"},""")))
            val config = client.bootstrap()
            assertEquals(30L, config.voice?.finishTimeoutSeconds)
            assertEquals(emptyList<Any>(), config.medicalLayer?.quickActions)
            assertEquals(server.loopbackUrl("/app/v1/uploads").toString(), config.documents?.uploadUrl)
            assertEquals("2026-11-20", config.clock.today)
            assertEquals(false, config.medicalLayer?.enabled)
            assertEquals("医学人设", config.personalPersona)
            assertEquals("好好听他说话", config.copy(medicalLayer = null).personalPersona)
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"text":"最近一次化验"}"""))
            assertEquals("最近一次化验", client.snapshotText(checkNotNull(config.medicalLayer?.snapshotUrl)))
            val request = server.takeRequest()
            assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
            assertEquals("/app/v1/snapshot", request.path)
        }
    }
}
