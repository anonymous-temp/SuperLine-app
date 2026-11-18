package com.superline.core.personal

import com.wangzan101.mika.core.cap.mcp.*
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PersonalReadToolsTest {
    private val catalogue = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/superline/tools.json")).readText()
    ).jsonObject.getValue("tools").jsonArray.map { mcpToolDescriptor(it.jsonObject) }

    @Test fun catalogueOffersOnlyThe22ReadsAndKeepsOriginalSchemas() {
        val turn = snapshot(catalogue)
        assertEquals(22, turn.specs.size)
        assertEquals(5, PersonalAgent.TOOLS.size)
        for (spec in turn.specs) {
            val original = catalogue.single { it.name == spec.name }
            assertEquals(original.inputSchema, Json.parseToJsonElement(spec.parametersJsonSchema))
        }
        val stringHint = mcpToolDescriptor(Json.parseToJsonElement(
            """{"name":"today","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":"true"}}"""
        ).jsonObject)
        val confirm = catalogue.single { it.name == "today" }.let {
            it.copy(annotations = it.annotations.copy(confirmRequired = true))
        }
        for (bad in listOf(stringHint, confirm, confirm.copy(name = "booking_submit"),
            confirm.copy(annotations = McpAnnotations(true, openWorldHint = true)))) {
            assertTrue(snapshot(listOf(bad)).specs.isEmpty())
        }
        val today = catalogue.single { it.name == "today" }
        assertTrue(snapshot(listOf(today, today)).specs.isEmpty())
        assertTrue(PersonalToolRegistry.snapshot("other", catalogue, emptySet(), null, true) { _, _, _ ->
            error("Unexpected dispatch")
        }.specs.isEmpty())
    }

    @Test fun blocksUnknownNamesAndIdentityArgumentsAndPreservesArrays() = runBlocking {
        val requests = mutableListOf<JsonObject>()
        val turn = snapshot(catalogue) { _, _, args ->
            requests += args
            McpResult(result(19))
        }
        assertTrue(turn.call(Part.ToolCall("c", "booking_submit", "{}")).isError)
        assertTrue(turn.call(Part.ToolCall("c", "status_read", """{"patient_id":"P000001"}""")).isError)
        assertFalse(turn.call(Part.ToolCall("c", "sched_constraints", """{"services":["lab","inject"]}""")).isError)
        assertEquals(JsonArray(listOf(JsonPrimitive("lab"), JsonPrimitive("inject"))), requests.single()["services"])
    }

    @Test fun twoInjectionQuestionsFetchFreshValuesWithoutStartingTasks() = runBlocking {
        val asked = mutableListOf<Int>()
        val registry = PersonalToolRegistry {
            val day = 19 + asked.size
            snapshot(catalogue) { _, name, _ ->
                assertEquals("status_read", name)
                asked += day
                McpResult(result(day))
            }
        }
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                assertTrue(tools.any { it.name == "status_read" })
                val last = messages.last().parts.single()
                val parts = if (last is Part.ToolResult) {
                    assertFalse(last.isError)
                    val envelope = Json.parseToJsonElement(last.content).jsonObject
                    val date = envelope.getValue("data").jsonObject.getValue("next_injection").jsonPrimitive.content
                    assertTrue(envelope.getValue("as_of").jsonPrimitive.content.startsWith(date))
                    listOf(Part.Text("下一针是$date。"))
                } else listOf(Part.ToolCall("lookup", "status_read", "{}"))
                return ModelReply(parts, StopReason.EndTurn, null)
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
            override fun remember(text: String, quote: String) = error("Unexpected write")
            override fun memory() = ""
        }
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val agent = PersonalAgent(store, scope, { model }, actions, toolRegistry = registry)
        try {
            repeat(2) { i ->
                agent.send("我下一针哪天")
                withTimeout(2000) {
                    store.state.first { it.messages.count { m -> m.role == "user" && m.handled } == i + 1 }
                }
                assertEquals("下一针是2026-11-${19 + i}。", store.state.value.messages.last().text)
            }
            assertEquals(listOf(19, 20), asked)
            assertTrue(store.state.value.tasks.isEmpty())
        } finally {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    private fun result(day: Int) = """{"ok":true,"server_time":"2026-11-${day}T09:00:00+08:00","today":"2026-11-${day}","as_of":"2026-11-${day}T09:00:00+08:00","data":{"next_injection":"2026-11-${day}"}}"""

    private fun snapshot(
        definitions: List<McpToolDescriptor>,
        call: suspend (String, String, JsonObject) -> McpResult = { _, _, _ -> error("Unexpected dispatch") },
    ) = PersonalToolRegistry.snapshot("superline", definitions, PersonalAgent.TOOLS.map { it.name }.toSet(), null, true, call)
}
