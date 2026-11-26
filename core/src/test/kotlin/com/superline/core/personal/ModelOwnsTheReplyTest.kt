package com.superline.core.personal

import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import java.time.OffsetDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * R18: no code reads the patient's words to decide what the reply says. The persona (from the server) tells the model
 * to open with emergency care when the situation calls for it; the app publishes the model's reply as written and
 * files nothing the model did not call.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelOwnsTheReplyTest {
    private class Store : PersonalStore {
        override val state = MutableStateFlow(PersonalState(greetingShown = true))
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private val time = OffsetDateTime.parse("2026-11-23T14:00:00+08:00")
    private val context = PersonalPromptContext("", "") { PersonalServerTime(time.toLocalDate(), time.toString(), time) }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) = Unit
        override fun revise(conversationId: String, instruction: String) = error("Unexpected revision")
        override fun cancel(conversationId: String) = "已请求停止"
        override fun remember(text: String, quote: String) = error("Unexpected local memory")
        override fun memory() = ""
    }

    private fun TestScope.agent(store: Store, registry: PersonalToolRegistry? = null, reply: () -> ModelReply): PersonalAgent {
        val client = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 1_000_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = reply()
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) = reply()
        }
        return PersonalAgent(store, backgroundScope, { client }, actions, promptContext = context, toolRegistry = registry)
    }

    @Test fun anUrgentMessageGetsTheModelsOwnReplyWithNothingPrependedOrFiled() = runTest {
        var checkins = 0
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("checkin", "", "{}")), setOf("checkin")) { call, _ ->
                if (call.name == "checkin") checkins++
                McpResult("""{"ok":true,"data":{}}""")
            }
        }
        for (words in listOf("出院第三天，我突然胸痛，喘不上气。", "我没有胸痛，也不喘。", "打针后总是潮热，晚上很难受。")) {
            val store = Store()
            agent(store, registry) { text("现在就打 120。") }.send(words)
            runCurrent()
            assertEquals(words, "现在就打 120。", store.state.value.messages.last().text)
        }
        assertEquals(0, checkins)
    }

    @Test fun aFailedTurnShowsItsOwnNoticeWhateverThePatientSaid() = runTest {
        val store = Store()
        agent(store) { throw ModelError.Network() }.send("胸口突然痛得厉害")
        runCurrent()
        val last = store.state.value.messages.last()
        assertTrue(last.error)
        assertFalse(last.text, "120" in last.text)
    }
}
