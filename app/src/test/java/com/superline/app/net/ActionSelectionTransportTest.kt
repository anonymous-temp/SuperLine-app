package com.superline.app.net

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.core.personal.*
import com.wangzan101.mika.core.personal.*
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.usage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class ActionSelectionTransportTest {
    @Test fun t10ClassifierJsonOptionsReachManagedProxyOnlyOnThisCall() = runBlocking {
        localServer().use { server ->
            val model = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).model("deepseek-flash", personal = true)
            for (classifying in listOf(true, false)) {
                server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"{}"},"finish_reason":"stop"}]}"""))
                if (classifying) model.complete("输出 JSON", emptyList(), emptyList(), ChatRequestOptions(thinking = false, jsonObject = true))
                else model.complete("聊天", emptyList(), emptyList())
                val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                if (classifying) {
                    assertEquals("disabled", body.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
                    assertEquals("json_object", body.getValue("response_format").jsonObject.getValue("type").jsonPrimitive.content)
                    assertTrue("JSON" in body.getValue("messages").toString())
                    assertFalse("tools" in body)
                } else assertFalse("response_format" in body)
            }
        }
    }

    @Test fun sd19NamedChoiceSurvivesStreamCutCompatibilityAndBufferedFallback() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val model = client.model("deepseek-flash", personal = true).metered(
                UsageSource("proxy", "proxy", "deepseek-flash", UsagePurpose.Main), UsageSink { _, _ -> }
            ) as StreamingChatModel
            val tools = listOf(ToolSpec("remember", "保存偏好", "{}"))
            val selected = ChatRequestOptions("remember", thinking = false)
            val cut = """{"choices":[{"delta":{"content":"我记住了","tool_calls":[{"index":0,"id":"partial","function":{"name":"remember","arguments":"{}"}}]}}]}"""
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: $cut\n\n"))
            server.enqueue(MockResponse().setResponseCode(400).setBody("unsupported stream_options"))
            server.enqueue(MockResponse().setResponseCode(400).setBody("unsupported stream"))
            val reply = """{"choices":[{"message":{"tool_calls":[{"id":"complete","type":"function","function":{"name":"remember","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""
            server.enqueue(MockResponse().setBody(reply))
            val final = model.completeStreaming("只办本轮的事", emptyList(), tools, selected) {}
            assertEquals(listOf("complete"), final.parts.filterIsInstance<Part.ToolCall>().map { it.id })
            assertEquals(4, server.requestCount)
            for (i in 0..3) {
                val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                assertEquals(i < 3, body.getValue("stream").jsonPrimitive.boolean)
                assertEquals(i < 2, "stream_options" in body)
                assertEquals(JsonPrimitive("disabled"), body.getValue("thinking").jsonObject["type"])
                val choice = body.getValue("tool_choice").jsonObject
                assertEquals(JsonPrimitive("function"), choice["type"])
                assertEquals(JsonPrimitive("remember"), choice.getValue("function").jsonObject["name"])
            }
            server.enqueue(MockResponse().setBody(reply))
            model.complete("另一次选择", emptyList(), tools, selected)
            assertTrue(server.takeRequest().body.readUtf8().contains("tool_choice"))
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"好"},"finish_reason":"stop"}]}"""))
            model.complete("继续聊天", emptyList(), tools)
            assertFalse(server.takeRequest().body.readUtf8().contains("tool_choice"))
        }
    }

    @Test fun sd19TruncatedCallNeverDispatchesAndTransportRetryWritesOnce() = runBlocking {
        localServer().use { server ->
            val delta = """{"index":0,"id":"c1","function":{"name":"remember","arguments":"{\"text\":\"我喜欢听京剧\"}"}}"""
            fun frame(finish: String) = """{"choices":[{"delta":{"content":"记下了","tool_calls":[$delta]}$finish}]}"""
            fun sse(events: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(events)
            server.enqueue(sse("data: ${frame("")}\n\n"))
            server.enqueue(sse("data: ${frame(",\"finish_reason\":\"tool_calls\"")}\n\ndata: [DONE]\n\n"))
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).model("deepseek-flash", personal = true)
            val store = object : PersonalStore {
                override val state = MutableStateFlow(PersonalState(greetingShown = true))
                @Synchronized override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
            }
            val memory = object : PersonalMemory {
                var writes = 0
                override suspend fun open() = ""
                override suspend fun recall(query: String) = ""
                override suspend fun remember(text: String, users: List<PersonalMessage>) = error("Expected typed write")
                override suspend fun write(text: String, users: List<PersonalMessage>, requestId: String?): MemoryWrite {
                    writes++
                    assertEquals(2, server.requestCount)
                    assertEquals(requestId, store.state.value.operations.single().requestId)
                    assertTrue(store.state.value.messages.none { it.role == "assistant" })
                    return MemoryWrite(MemoryStage.Saving, "正在保存。")
                }
            }
            val actions = object : PersonalActions {
                override fun start(conversationId: String, goal: String) = error("Unexpected task")
                override fun revise(conversationId: String, instruction: String) = error("Unexpected revision")
                override fun cancel(conversationId: String) = error("Unexpected cancellation")
                override fun remember(text: String, quote: String) = error("Unexpected local memory")
                override fun memory() = ""
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val agent = PersonalAgent(store, scope, { client }, actions, serverMemory = memory, actionOwner = { "subject" })
                agent.send("记住，我喜欢听京剧")
                val state = withTimeout(10_000) { store.state.first { s -> s.messages.any { it.role == "assistant" } } }
                assertEquals(1, memory.writes)
                assertEquals("正在记：我喜欢听京剧。", state.messages.last().text)
                assertEquals(2, server.requestCount)
                assertEquals(server.takeRequest().body.readUtf8(), server.takeRequest().body.readUtf8())
            } finally { scope.cancel() }
        }
    }
}
