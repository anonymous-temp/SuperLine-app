package com.superline.core.personal

import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PersonalTurnSpeedTest {
    @Test fun concurrentReadsKeepCallOrderAndConfirmationsAreBarriers() = runTest {
        val calls = listOf("ledger_query", "baseline", "booking_submit", "trial_match_start", "status_read")
            .mapIndexed { i, name -> Part.ToolCall("id$i", name, "{}") }
        val finished = mutableListOf<String>()
        val paired = mutableListOf<String>()
        val running = mutableSetOf<String>()
        dispatchPersonalTools(calls, { !PersonalToolRegistry.confirmed(it.name) }, { call ->
            if (PersonalToolRegistry.confirmed(call.name)) assertTrue(running.isEmpty())
            running += call.name
            delay(if (call.name == "ledger_query") 30 else 10)
            if (PersonalToolRegistry.confirmed(call.name)) assertEquals(setOf(call.name), running)
            finished += call.name
            running -= call.name
            Part.ToolResult(call.id, call.name, false)
        }) { call, result ->
            assertEquals(call.id, result.callId)
            assertEquals(call.name, result.content)
            paired += call.id
        }
        assertEquals(listOf("baseline", "ledger_query", "booking_submit", "trial_match_start", "status_read"), finished)
        assertEquals(calls.map { it.id }, paired)
        assertEquals("等你确认…", personalToolProgress("booking_submit"))
        assertTrue(personalToolProgress("ledger_query").contains("化验"))
    }

    @Test fun firstTextPrecedesFinalMessageAndTimingContainsOnlyCounters() = runTest {
        val release = CompletableDeferred<Unit>()
        val model = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 32768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = error("Expected streaming")
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit): ModelReply {
                onText("好")
                release.await()
                return ModelReply(listOf(Part.Text("好的。")), StopReason.EndTurn, null)
            }
        }
        val store = object : PersonalStore {
            override val state = MutableStateFlow(PersonalState())
            override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
        }
        val actions = object : PersonalActions {
            override fun start(conversationId: String, goal: String) = error("unexpected")
            override fun revise(conversationId: String, instruction: String) = error("unexpected")
            override fun cancel(conversationId: String) = error("unexpected")
            override fun remember(text: String, quote: String) = error("unexpected")
            override fun memory() = ""
        }
        val timings = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { model }, actions,
            promptContext = PersonalPromptContext("人设", "您好") { null }, logTiming = { timings += it })
        agent.send("你好")
        runCurrent()
        assertEquals("好", agent.preview.value)
        assertEquals("user", store.state.value.messages.last().role)
        release.complete(Unit)
        runCurrent()
        assertEquals("好的。", store.state.value.messages.last().text)
        assertEquals("", agent.preview.value)
        assertTrue(timings.single().matches(Regex("first_text_ms=\\d+ full_reply_ms=\\d+ tool_calls=0 completed=true")))
    }

    @Test fun promptRefreshesAfterWritesExpiryAndOmitsDisabledLayer() = runTest {
        var now = 0L
        var calls = 0
        var enabled = true
        val cache = PatientSnapshot({ now }) { "快照${++calls}" }
        val context = PersonalPromptContext("服务端人设", "", cache, { enabled }) { null }
        suspend fun prompt() = context.compose("基础能力", "服务端日期")
        assertTrue(prompt().contains("快照1"))
        now = 60_000
        assertTrue(prompt().contains("快照1"))
        now++
        assertTrue(prompt().contains("快照2"))
        cache.invalidate()
        assertTrue(prompt().contains("快照3"))
        enabled = false
        assertEquals("基础能力\n服务端日期", prompt())
        assertEquals(3, calls)
        assertNull(PatientSnapshot { delay(3_000); "超时" }.get())
    }
}
