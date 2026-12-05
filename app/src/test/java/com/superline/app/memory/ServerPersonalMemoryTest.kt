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
    @Test fun rememberForwardsOptionalProfileFieldsWithoutChangingThem() = runBlocking {
        val calls = mutableListOf<JsonObject>()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { _, args ->
            calls += args
            McpResult("""{"ok":true,"data":{"status":"remembered","line_id":"mem:1"}}""")
        }
        val users = listOf(PersonalMessage("message", "user", "Please call me by my nickname.", 1))
        memory.write("Preferred nickname", users, addressAs = "Nickname", category = "about")
        memory.write("Another note", users)
        assertEquals("Nickname", calls.first()["address_as"]?.jsonPrimitive?.content)
        assertEquals("about", calls.first()["category"]?.jsonPrimitive?.content)
        assertFalse("address_as" in calls.last())
        assertFalse("category" in calls.last())
    }

    @Test fun usesServerOpeningRememberAndRecallWithTheActualExplicitMessage() = runBlocking {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { name, args ->
            calls += name to args
            val data = when (name) {
                "mem_open" -> """{"address_as":"老王","habits":["周四上午"],"ignored":"injected"}"""
                "mem_recall" -> """{"items":[{"line_id":"mem:1","text":"周四上午","original":"这句话不用放到提示中"}]}"""
                else -> """{"status":"remembered","line_id":"mem:1"}"""
            }
            McpResult("""{"ok":true,"data":$data}""")
        }
        val quote = "以后复诊都约周四上午，记住"
        val users = listOf(PersonalMessage("a", "user", quote, 1), PersonalMessage("b", "user", "今天下雨", 2))
        assertTrue(memory.open().contains("老王"))
        assertFalse(memory.open().contains("injected"))
        val saved = memory.remember("复诊约周四上午", users)
        assertTrue(saved.startsWith("记下了"))
        assertFalse(saved.contains("mem:"))
        memory.remember("复诊约周四上午", users)
        // The source is the patient's own last two messages, as said.
        assertEquals("$quote\n今天下雨", calls[2].second["source_text"]?.jsonPrimitive?.content)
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
        assertTrue(memory.remember("周四", listOf(user.copy(role = "assistant"))).contains("哪件事"))
        assertEquals(0, calls)
        assertTrue(memory.open().contains("想不起来"))
        assertTrue(memory.remember("我喜欢周四上午", listOf(user)).contains("想不起来"))
        assertTrue(memory.recall("周四").contains("想不起来"))
        assertEquals(3, calls)
    }

    @Test fun writesTheLineTheModelChoseWithThePatientsOwnWordsAndNoAppJudgement() = runBlocking {
        val calls = mutableListOf<JsonObject>()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { name, args ->
            assertEquals("mem_remember", name)
            calls += args
            McpResult("""{"ok":true,"data":{"status":"remembered","line_id":"mem:1"}}""")
        }
        val quote = "以后抽血都约早上第一个号，记住"
        val request = PersonalMessage("a", "user", quote, 1)
        // Paraphrases, an opposite and an unrelated line: the app used to judge these with word lists. Now it does
        // not read them; what to remember is the model's call and the service validates its own arguments.
        for (text in listOf("采血预约上午首号", "抽血不要约早上第一个号", "喜欢喝茶")) {
            assertTrue(text, memory.remember(text, listOf(request)).startsWith("记下了"))
        }
        assertEquals(listOf("采血预约上午首号", "抽血不要约早上第一个号", "喜欢喝茶"), calls.map { it.getValue("text").jsonPrimitive.content })
        assertEquals(List(3) { quote }, calls.map { it.getValue("source_text").jsonPrimitive.content })
        val yes = PersonalMessage("b", "user", "对。", 2)
        memory.remember("抽血一律约早上第一个号", listOf(request, yes))
        assertEquals("$quote\n对。", calls.last().getValue("source_text").jsonPrimitive.content)
        // Two long messages: the latest one alone, bounded by the service's 200 code points.
        val long = PersonalMessage("c", "user", "说".repeat(300), 3)
        memory.remember("别的事", listOf(request, long))
        assertEquals("说".repeat(200), calls.last().getValue("source_text").jsonPrimitive.content)
        // No patient words at all (only the assistant spoke): nothing to attach, nothing written.
        assertTrue(memory.remember("别的事", listOf(request.copy(role = "assistant"))).contains("哪件事"))
        assertEquals(5, calls.size)
    }

    @Test fun theModelsRememberCallIsWrittenWithThePatientQuote() = runBlocking {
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
        var invocation = 0
        val offered = mutableListOf<List<String>>()
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 1_000_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                offered += tools.map { it.name }
                val remember = tools.single { it.name == "remember" }
                val schema = Json.parseToJsonElement(remember.parametersJsonSchema).jsonObject
                assertEquals(setOf("text", "address_as", "category"), schema.getValue("properties").jsonObject.keys)
                assertEquals(listOf("text"), schema.getValue("required").jsonArray.map { it.jsonPrimitive.content })
                return when (invocation++) {
                    0 -> ModelReply(listOf(Part.ToolCall("c", "remember", """{"text":"抽血一律约早上第一个号"}""")), StopReason.ToolUse, null)
                    1 -> {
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
            val done = withTimeout(5000) { store.state.first { s -> s.messages.any { it.role == "assistant" } } }
            assertEquals("已经记住了。", done.messages.last().text)
            assertEquals(quote, writes.single().getValue("source_text").jsonPrimitive.content)
            assertEquals("抽血一律约早上第一个号", writes.single().getValue("text").jsonPrimitive.content)
            assertEquals(2, invocation)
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
                PersonalTurnPart("assistant", "SuperLine 的回复", "2026-11-18T09:00:01+08:00"),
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
