package com.superline.app.personal

import com.superline.app.memory.ServerPersonalMemory
import com.superline.core.inbox.InboxMessage
import com.superline.core.personal.PersonalPromptContext
import com.superline.core.personal.PersonalServerTime
import com.superline.core.personal.PersonalToolRegistry
import java.time.LocalDate
import com.superline.core.personal.completePersonalTurn
import com.wangzan101.mika.core.cap.mcp.*
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class R2ProbeConversationTest {
    private class Store : PersonalStore {
        override val state = MutableStateFlow(PersonalState())
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) = error("Unexpected task")
        override fun revise(conversationId: String, instruction: String): String = error("Unexpected task")
        override fun cancel(conversationId: String): String = error("Unexpected task")
        override fun remember(text: String, quote: String): String = error("Unexpected memory write")
        override fun memory() = ""
    }

    private fun model(
        observe: (List<Message>) -> Unit = {},
        next: (String, List<ToolSpec>) -> List<Part>,
    ) = object : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 16384, reasoning = false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            observe(messages)
            val parts = next(system, tools)
            val stop = if (parts.any { it is Part.ToolCall }) StopReason.ToolUse else StopReason.EndTurn
            return ModelReply(parts, stop, null)
        }
    }

    private val reminder = McpToolDescriptor("reminder_set", "设提醒",
        Json.parseToJsonElement("""{"type":"object","properties":{"text":{"type":"string"},"at":{"type":"string"}}}""").jsonObject,
        McpAnnotations(readOnlyHint = false))

    @Test fun equivalentReminderHasOneLogicalWriteId() = runTest {
        val ids = mutableListOf<String>()
        val registry = PersonalToolRegistry {
            PersonalToolRegistry.snapshot("superline", listOf(reminder), emptySet(), null, true) { _, _, args ->
                ids += args.getValue("request_id").jsonPrimitive.content
                McpResult("Uncertain result", isError = true)
            }
        }
        var step = 0
        val client = model { _, _ ->
            when (++step) {
                1 -> listOf(Part.ToolCall("a", "reminder_set", """{"text":"带伞","at":"2026-11-19T08:00:00+08:00","reason":"first audit note"}"""))
                2 -> listOf(Part.ToolCall("b", "reminder_set", """{"at":"2026-11-19T08:00:00+08:00","text":"带伞","reason":"second audit note"}"""))
                else -> listOf(Part.Text("已停止。"))
            }
        }
        val agent = PersonalAgent(Store(), backgroundScope, { client }, actions, toolRegistry = registry)
        agent.send("提醒我明早八点带伞。")
        runCurrent()
        assertEquals(2, ids.size)
        assertEquals("Distinct request IDs for one reminder", 1, ids.distinct().size)
    }

    @Test fun inboxBackgroundStaysOutsideSystemInstructions() = runTest {
        val background = "复查报告已归档。"
        var prompt: String? = null
        var names: List<String>? = null
        var messages = emptyList<Message>()
        val shown = "有一条新消息。"
        val registry = PersonalToolRegistry {
            PersonalToolRegistry.snapshot("superline", listOf(reminder), emptySet(), null, true) { _, _, _ ->
                error("Unexpected write")
            }
        }
        val agent = PersonalAgent(Store(), backgroundScope, { model(observe = { messages = it.toList() }) { system, tools ->
            prompt = system
            names = tools.map { it.name }
            listOf(Part.Text("收到了。"))
        } }, actions, toolRegistry = registry)
        agent.receiveInbox("P000043", InboxMessage(7, 1, "lab_result", shown, background, null))
        runCurrent()
        assertEquals(emptyList<String>(), names)
        assertFalse("Inbox event text in system role", background in checkNotNull(prompt) || shown in checkNotNull(prompt))
        assertFalse("Inbox prompt contains main-chat write instructions", "checkin" in checkNotNull(prompt))
        val data = messages.last()
        assertEquals(Role.User, data.role)
        assertEquals(Author.Mika, data.author)
        val text = (data.parts.single() as Part.Text).text
        assertTrue("服务端背景" in text && background in text)
        assertTrue("已显示的 SuperLine 消息" in text && shown in text)
    }

    @Test fun patientOutboxPreservesPatientWordsAndAssistantRole() {
        val question = PersonalMessage("u", "user", "早上好。", 1, handled = false)
        val answer = PersonalMessage("a", "assistant", "早上好，有什么想聊的？", 2)
        val state = completePersonalTurn(PersonalState(messages = listOf(question)), listOf(question), answer, "subject")
        assertEquals(
            listOf("user" to question.text, "assistant" to answer.text),
            state.turnOutbox.single().parts.map { it.role to it.text },
        )
    }

    @Test fun assistantOnlyInboxReplyDoesNotCreatePatientTurn() {
        val reply = PersonalMessage("inbox:7:reply", "assistant", "收到了。", 3)
        val state = completePersonalTurn(PersonalState(), emptyList(), reply, "subject")
        assertEquals(reply, state.messages.single())
        assertEquals("Patient turns created from an assistant-only reply", 0, state.turnOutbox.size)
    }

    // R18: the app no longer reads the patient's words to decide whether a record write may happen (counts, negation,
    // relative dates). The model chooses the values; the app attaches the words as the source; the server validates.
    @Test fun aCheckinCarriesTheCurrentPatientWordsAsItsSourceAndTheModelsValues() = runTest {
        val fields = """{"pads":{"type":"integer"},"nocturia":{"type":"integer"},"observed_at":{"type":"string"},"source_text":{"type":"string"}}"""
        val words = "昨晚起夜两次，前天用了一片。"
        val (sent, _) = exerciseRecordWrite("checkin", fields, words, """{"pads":1,"observed_at":"2026-11-16","source_text":"模型编的引文"}""")
        assertEquals(words, sent.single()["source_text"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(1), sent.single()["pads"])
        assertEquals("2026-11-16", sent.single()["observed_at"]?.jsonPrimitive?.content)
    }

    @Test fun aLedgerWriteCarriesThePatientLineAndTheModelsValue() = runTest {
        val fields = """{"point":{"type":"string"},"value":{},"observed_at":{"type":"string"},"source_text":{"type":"string"}}"""
        val line = "2026年11月16日，总PSA 0.24 ng/mL"
        val (accepted, _) = exerciseRecordWrite("ledger_add", fields, line, """{"point":"x_tpsa","value":0.24,"source_text":"伪造化验单"}""")
        assertEquals(line, accepted.single()["source_text"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(0.24), accepted.single()["value"])
        assertFalse("observed_at" in accepted.single())
    }

    private suspend fun kotlinx.coroutines.test.TestScope.exerciseRecordWrite(
        name: String, fields: String, source: String, args: String,
    ): Pair<List<JsonObject>, String> {
        val tool = McpToolDescriptor(name, "写入",
            Json.parseToJsonElement("""{"type":"object","properties":$fields}""").jsonObject, McpAnnotations(readOnlyHint = false))
        val dispatched = mutableListOf<JsonObject>()
        val registry = PersonalToolRegistry {
            PersonalToolRegistry.snapshot("superline", listOf(tool), emptySet(), null, true) { _, _, sent ->
                dispatched += sent
                McpResult("No write performed", isError = true)
            }
        }
        var step = 0
        var feedback = ""
        val client = model(observe = { history ->
            feedback = (history.last().parts.singleOrNull() as? Part.ToolResult)?.content.orEmpty()
        }) { _, _ ->
            if (++step == 1) listOf(Part.ToolCall("c", name, args)) else listOf(Part.Text("我再核对一下。"))
        }
        val clock = PersonalPromptContext("你叫 SuperLine。", "") {
            PersonalServerTime(LocalDate.parse("2026-11-18"), "本轮服务端日期：2026-11-18")
        }
        val agent = PersonalAgent(Store(), backgroundScope, { client }, actions, promptContext = clock, toolRegistry = registry)
        agent.send(source)
        runCurrent()
        return dispatched to feedback
    }

    @Test fun aMemoryWriteSendsTheModelsLineWithThePatientsWords() = runTest {
        val dispatched = mutableListOf<JsonObject>()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { _, args ->
            dispatched += args
            McpResult("""{"ok":true,"data":{"status":"remembered","line_id":"mem:1"}}""")
        }
        val source = PersonalMessage("u", "user", "记住我不喜欢上午。", 1)
        assertTrue(memory.remember("不喜欢上午", listOf(source)).startsWith("记下了"))
        assertEquals("不喜欢上午", dispatched.single()["text"]?.jsonPrimitive?.content)
        assertEquals(source.text, dispatched.single()["source_text"]?.jsonPrimitive?.content)
    }
}
