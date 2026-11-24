package com.superline.app.memory

import com.superline.app.net.SuperlineClient
import com.superline.core.personal.PersonalOutboxTurn
import com.superline.core.personal.PersonalTurnPart
import com.wangzan101.mika.core.cap.mcp.*
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.PersonalActions
import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.core.personal.PersonalStore
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ServerPersonalMemoryTest {
    @Test fun usesServerOpeningRememberAndRecallWithTheActualExplicitMessage() = runBlocking {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { name, args ->
            calls += name to args
            val data = when (name) {
                "mem_open" -> """{"address_as":"周叔","habits":["周四上午"],"ignored":"injected"}"""
                "mem_recall" -> """{"items":[{"line_id":"mem:1","text":"周四上午","original":"这句话不用放到提示中"}]}"""
                else -> """{"status":"remembered","line_id":"mem:1"}"""
            }
            McpResult("""{"ok":true,"data":$data}""")
        }
        val quote = "以后复诊都约周四上午，记住"
        val users = listOf(PersonalMessage("a", "user", quote, 1), PersonalMessage("b", "user", "今天下雨", 2))
        assertTrue(memory.open().contains("周叔"))
        assertFalse(memory.open().contains("injected"))
        val saved = memory.remember("复诊约周四上午", users)
        assertTrue(saved.startsWith("记下了"))
        assertFalse(saved.contains("mem:"))
        memory.remember("复诊约周四上午", users)
        assertEquals(quote, calls[2].second["source_text"]?.jsonPrimitive?.content)
        assertEquals(calls[2].second["request_id"], calls[3].second["request_id"])
        val recalled = memory.recall("周四".repeat(100))
        assertTrue(recalled.contains("周四上午"))
        assertFalse(recalled.contains("这句话不用放到提示中"))
        assertEquals(120, calls.last().second["query"]?.jsonPrimitive?.content?.length)
        assertEquals(8, calls.last().second["limit"]?.jsonPrimitive?.int)
    }

    @Test fun t9RecallPreservesReportedOriginAndHandlesEmptyAndUnavailableReads() = runBlocking {
        val responses = listOf(
            """{"ok":true,"data":{"items":[{"text":"喜欢听京剧"}]},"warnings":["云端暂时没连上，先显示本机记录。"]}""",
            """{"ok":true,"data":{"items":[{"text":"喜欢听京剧"}],"cloud_verified":true}}""",
            """{"ok":true,"data":{"items":[]}}""",
            """{"ok":false,"error":{"code":"unavailable"}}""",
        ).iterator()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { name, args ->
            assertEquals("mem_recall", name)
            assertEquals("京剧", args["query"]?.jsonPrimitive?.content)
            McpResult("兼容文本", structuredContent = Json.parseToJsonElement(responses.next()).jsonObject)
        }
        assertEquals("我记得的有：「喜欢听京剧」。", memory.recall("京剧"))
        assertEquals("我记得的有：「喜欢听京剧」。", memory.recall("京剧"))
        assertEquals("我没记过这件事。", memory.recall("京剧"))
        assertTrue("想不起来" in memory.recall("京剧"))
    }

    @Test fun switchExplicitRequestAndUnavailableNeverFallBackToLocalMemory() = runBlocking {
        var enabled = false
        var calls = 0
        val memory = ServerPersonalMemory({ enabled }, { "subject" }) { _, _ ->
            calls++
            McpResult("""{"ok":false,"error":{"code":"unavailable"}}""", true)
        }
        val user = PersonalMessage("a", "user", "记住我喜欢周四上午", 1)
        assertTrue(memory.open().contains("关了"))
        assertTrue(memory.recall("周四").contains("关了"))
        assertTrue(memory.remember("周四", listOf(user)).contains("关了"))
        assertEquals(0, calls)
        enabled = true
        assertTrue(memory.remember("周四", listOf(user.copy(text = "别记住这句"))).contains("哪件事"))
        assertTrue(memory.remember("周四", listOf(user.copy(role = "assistant"))).contains("哪件事"))
        assertEquals(0, calls)
        assertTrue(memory.open().contains("想不起来"))
        assertTrue(memory.remember("我喜欢周四上午", listOf(user)).contains("想不起来"))
        assertTrue(memory.recall("周四").contains("想不起来"))
        assertEquals(3, calls)
    }

    @Test fun remembersBloodDrawParaphrasesWithTheActualPatientQuote() = runBlocking {
        val calls = mutableListOf<JsonObject>()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { name, args ->
            assertEquals("mem_remember", name)
            calls += args
            McpResult("""{"ok":true,"data":{"status":"remembered","line_id":"mem:1"}}""")
        }
        val quote = "以后抽血都约早上第一个号，记住"
        val request = PersonalMessage("a", "user", quote, 1)
        val variants = listOf(
            "抽血一律约早上第一个号",
            "抽血约早上第一个号",
            "采血预约上午首号",
            "验血安排在清早最早的时段",
        )
        for (text in variants) {
            assertTrue(text, memory.remember(text, listOf(request)).startsWith("记下了"))
        }
        val yes = PersonalMessage("b", "user", "对。", 2)
        assertTrue(memory.remember(variants[0], listOf(request, yes)).startsWith("记下了"))
        assertEquals(List(5) { quote }, calls.map { it.getValue("source_text").jsonPrimitive.content })
        assertEquals(calls.first()["request_id"], calls.last()["request_id"])
        val clarified = request.copy(text = "以后抽血都约早上第一个号")
        assertTrue(memory.remember(variants[0], listOf(clarified, yes)).startsWith("记下了"))
        assertEquals(clarified.text, calls.last().getValue("source_text").jsonPrimitive.content)
        val latest = yes.copy(text = "记一下，以后打针约下午")
        assertTrue(memory.remember("注射安排在午后", listOf(request, latest)).startsWith("记下了"))
        assertEquals(latest.text, calls.last().getValue("source_text").jsonPrimitive.content)
    }

    @Test fun blocksOppositeOrUnrelatedMemoryWithASpecificReason() = runBlocking {
        val memory = ServerPersonalMemory({ true }, { "subject" }) { _, _ -> error("Unexpected write") }
        val request = PersonalMessage("a", "user", "以后抽血都约早上第一个号，记住", 1)
        for (text in listOf("抽血不要约早上第一个号", "抽血约下午第一个号", "抽血约早上最后一个号", "抽血约早上第三个号")) {
            assertTrue(text, memory.remember(text, listOf(request)).contains("反了"))
        }
        for (text in listOf("打针约早上第一个号", "早上第一个号预约打针", "抽血后约打针", "喜欢喝茶")) {
            assertTrue(text, memory.remember(text, listOf(request)).contains("对不上"))
        }
        val previous = request.copy(text = "不要约早上第一个号抽血，记住")
        assertTrue(memory.remember("抽血预约早上第一个号", listOf(previous)).contains("反了"))
        val alternatives = request.copy(text = "抽血不约上午，约下午，记一下")
        assertTrue(memory.remember("抽血约上午，不约下午", listOf(alternatives)).contains("反了"))
        assertTrue(memory.remember("抽血约早上第一个号", listOf(request, request.copy(text = "别记这条"))).contains("哪件事"))
        assertTrue(memory.remember("抽血约早上第一个号", listOf(request.copy(text = "对"))).contains("哪件事"))
    }

    @Test fun theModelRelaysTheReasonAndThePreviousPatientQuoteIsUsedAfterConfirmation() = runBlocking {
        val writes = mutableListOf<JsonObject>()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { name, args ->
            if (name == "mem_open") McpResult("""{"ok":true,"data":{}}""")
            else {
                assertEquals("mem_remember", name)
                writes += args
                McpResult("""{"ok":true,"data":{"status":"remembered","line_id":"mem:1"}}""")
            }
        }
        val store = object : PersonalStore {
            override val state = MutableStateFlow(PersonalState())
            override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
        }
        val actions = object : PersonalActions {
            override fun start(conversationId: String, goal: String) = error("Unexpected task")
            override fun revise(conversationId: String, instruction: String) = error("Unexpected task")
            override fun cancel(conversationId: String) = error("Unexpected task")
            override fun remember(text: String, quote: String) = error("Unexpected local write")
            override fun memory() = ""
        }
        val quote = "以后抽血都约早上第一个号，记住"
        val question = "你是要约早上第一个号，还是不要？"
        fun remember(id: String, text: String) =
            ModelReply(listOf(Part.ToolCall(id, "remember", """{"text":"$text"}""")), StopReason.ToolUse, null)
        var invocation = 0
        val offered = mutableListOf<List<String>>()
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 128_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                offered += tools.map { it.name }
                return when (invocation++) {
                    0 -> remember("opposite", "抽血不约早上第一个号")
                    1 -> {
                        // The service's reason reaches the model as the tool result; the model asks in its own words.
                        assertTrue((messages.last().parts.single() as Part.ToolResult).content.contains("反了"))
                        ModelReply(listOf(Part.Text(question)), StopReason.EndTurn, null)
                    }
                    2 -> remember("confirmed", "抽血一律约早上第一个号")
                    3 -> {
                        assertTrue((messages.last().parts.single() as Part.ToolResult).content.contains("记下了"))
                        ModelReply(listOf(Part.Text("已经记住了。")), StopReason.EndTurn, null)
                    }
                    else -> error("Unexpected additional model call")
                }
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val agent = PersonalAgent(store, scope, { model }, actions, serverMemory = memory)
            agent.send(quote)
            val first = withTimeout(5000) { store.state.first { s -> s.messages.any { it.role == "assistant" } } }
            assertEquals(question, first.messages.last().text)
            assertTrue(writes.isEmpty())
            agent.send("对")
            val second = withTimeout(5000) { store.state.first { s -> s.messages.count { it.role == "assistant" } == 2 } }
            assertEquals("已经记住了。", second.messages.last().text)
            assertEquals(quote, writes.single().getValue("source_text").jsonPrimitive.content)
            assertEquals(4, invocation)
            // The same catalogue at every step, with the memory tools of a patient whose memory is on.
            assertEquals(1, offered.distinct().size)
            assertTrue(offered.first().containsAll(listOf("delegate_task", "remember", "recall_history", "forget_memory", "update_memory")))
        } finally {
            scope.cancel()
        }
    }

    @Test fun turnsEndpointKeepsRequestPendingWhenMemoryIsUnavailableDespiteHttp202() = runBlocking {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val client = SuperlineClient(server.url("/").toString(), { "fake-device" })
            val turn = PersonalOutboxTurn("private-owner", "turn-fixed-123", listOf(
                PersonalTurnPart("user", "我说的话", "2026-11-18T09:00:00+08:00"),
                PersonalTurnPart("assistant", "小茵的回复", "2026-11-18T09:00:01+08:00"),
            ))
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"accepted":true,"memory_unavailable":true}"""))
            assertFalse(client.submitTurn(turn))
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"accepted":true,"kept":1}"""))
            assertTrue(client.submitTurn(turn))
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertEquals("POST", first.method)
            assertEquals("/app/v1/turns", first.path)
            assertEquals("Bearer fake-device", first.getHeader("Authorization"))
            val body = first.body.readUtf8()
            assertEquals(body, second.body.readUtf8())
            val json = Json.parseToJsonElement(body).jsonObject
            assertEquals(setOf("request_id", "turn"), json.keys)
            assertEquals("turn-fixed-123", json["request_id"]?.jsonPrimitive?.content)
            assertEquals(listOf("user", "assistant"), json["turn"]?.jsonArray?.map { it.jsonObject["role"]?.jsonPrimitive?.content })
        }
    }


    @Test fun fx1ForgetAndUpdateSendTypedWritesAndReadOnlyTheServiceReceipt() = runBlocking {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val replies = listOf(
            """{"ok":true,"data":{"status":"forgotten","text":"复诊陪同人称呼是哥哥","original":"我的复诊陪同人称呼是哥哥"}}""",
            """{"ok":true,"data":{"status":"ambiguous","candidates":[{"line_id":"mem:1","text":"复诊时间偏好是周一下午"},{"line_id":"mem:2","text":"复查时间偏好是周三上午"}]}}""",
            """{"ok":false,"error":{"code":"not_found","message":"没找到"}}""",
            """{"ok":true,"data":{"status":"updated","text":"复查偏好的时间是周三上午","old_text":"复查偏好的时间是周一下午","original":"复查偏好的时间是周一下午"}}""",
            """{"ok":true,"data":{"status":"remembered"}}""",
        ).iterator()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { name, args ->
            calls += name to args
            McpResult("兼容文本", structuredContent = Json.parseToJsonElement(replies.next()).jsonObject)
        }
        val forgotten = memory.forget("复诊陪同人称呼", "pw-forget-1")
        assertEquals("forgotten", forgotten.stage)
        assertEquals("复诊陪同人称呼是哥哥", forgotten.text)
        assertEquals("mem_forget", calls[0].first)
        assertEquals("复诊陪同人称呼", calls[0].second["text"]?.jsonPrimitive?.content)
        assertEquals("pw-forget-1", calls[0].second["request_id"]?.jsonPrimitive?.content)
        val ambiguous = memory.forget("时间偏好", "pw-forget-2")
        assertEquals("ambiguous", ambiguous.stage)
        assertEquals(listOf("「复诊时间偏好是周一下午」", "「复查时间偏好是周三上午」"), ambiguous.candidates)
        assertEquals("not_found", memory.forget("宠物名字", "pw-forget-3").stage)
        val updated = memory.update("复查偏好的时间", "周一下午", "周三上午", "复查偏好的时间是周三上午", "把复查偏好从周一下午改为周三上午", "pw-update-1")
        assertEquals("updated", updated.stage)
        assertEquals("复查偏好的时间是周三上午", updated.text)
        assertEquals("复查偏好的时间是周一下午", updated.previous)
        assertEquals("mem_update", calls[3].first)
        assertEquals("周一下午", calls[3].second["old_value"]?.jsonPrimitive?.content)
        assertEquals("周三上午", calls[3].second["new_value"]?.jsonPrimitive?.content)
        // A status the service did not report as forgotten is never read as done.
        assertEquals("unknown", memory.forget("称呼", "pw-forget-4").stage)
    }

    @Test fun fx1ForgetNeverClaimsSuccessWithoutAReceipt() = runBlocking {
        val broken = ServerPersonalMemory({ true }, { "subject" }) { _, _ -> throw java.io.IOException("down") }
        assertEquals("unknown", broken.forget("称呼", "pw-x-1").stage)
        val failed = ServerPersonalMemory({ true }, { "subject" }) { _, _ -> McpResult("坏了", isError = true, structuredContent = Json.parseToJsonElement("""{"ok":false,"error":{"code":"unavailable"}}""").jsonObject) }
        assertEquals("unavailable", failed.forget("称呼", "pw-x-2").stage)
        assertEquals("unavailable", failed.update("称呼", null, "老周", "称呼是老周", "把称呼改成老周", "pw-x-3").stage)
        val off = ServerPersonalMemory({ false }, { "subject" }) { _, _ -> error("must not be called") }
        assertEquals("disabled", off.forget("称呼", "pw-x-4").stage)
        val noOwner = ServerPersonalMemory({ true }, { null }) { _, _ -> error("must not be called") }
        assertEquals("unavailable", noOwner.forget("称呼", "pw-x-5").stage)
    }
}
