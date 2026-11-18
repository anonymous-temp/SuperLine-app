package com.superline.core.personal

import com.wangzan101.mika.core.personal.*
import com.wangzan101.mika.core.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TurnOutboxTest {
    @Test fun completedBatchAndAssistantAreAtomicAndOldJsonDecodes() {
        val legacy = decodePersonalState(Json, """{"messages":[{"id":"u1","role":"user","text":"问题","at":0,"handled":false}]}""")
        assertTrue(legacy.turnOutbox.isEmpty())
        val late = PersonalMessage("u2", "user", "另一个问题", 4000, handled = false)
        val assistant = PersonalMessage("a", "assistant", "回答", 2000)
        val draft = legacy.copy(messages = legacy.messages + late)
        val done = completePersonalTurn(draft, legacy.messages, assistant, "patient-scope")
        assertTrue(draft.turnOutbox.isEmpty())
        assertTrue(done.messages.first().handled)
        assertFalse(done.messages[1].handled)
        assertEquals(assistant, done.messages.last())
        val persisted = Json.encodeToString(PersonalState.serializer(), done)
        val restarted = decodePersonalState(Json, persisted)
        val turn = restarted.turnOutbox.single()
        assertEquals(listOf("问题", "回答"), turn.parts.map { it.text })
        assertTrue(turn.parts.all { it.ts.endsWith("+08:00") })
        assertEquals(turn.requestId, done.turnOutbox.single().requestId)
    }

    @Test fun dropsLegacyAssistantOnlyTurnsBeforeDelivery() = runTest {
        val user = PersonalMessage("user", "user", "原话", 500, handled = false)
        val assistant = PersonalMessage(java.util.UUID.randomUUID().toString(), "assistant", "回答", Long.MAX_VALUE)
        val legacy = PersonalOutboxTurn("subject", "turn-inbox:1:reply-1000",
            listOf(PersonalTurnPart("assistant", "续说", "2026-11-18T08:00:00+08:00")))
        val state = completePersonalTurn(
            PersonalState(messages = listOf(user), turnOutbox = listOf(legacy)),
            listOf(user), assistant, "subject",
        )
        val pending = state.turnOutbox.last()
        assertTrue(pending.requestId.matches(Regex("[A-Za-z0-9_.:-]{8,80}")))
        val store = FakeStore(state)
        val delivered = mutableListOf<String>()
        backgroundScope.launch {
            drainPersonalTurns(store, MutableStateFlow("subject")) { turn ->
                delivered += turn.requestId
                true
            }
        }
        runCurrent()
        assertEquals(listOf(pending.requestId), delivered)
        assertTrue(store.state.value.turnOutbox.isEmpty())
    }

    @Test fun responseLossRestartAndConcurrentEnqueueRetrySameIdInOrderAndIsolateOwner() = runTest {
        val u = PersonalMessage("u", "user", "原话", 2000, handled = false)
        val s = PersonalState(messages = listOf(u))
        val first = completePersonalTurn(s, listOf(u), PersonalMessage("a", "assistant", "一", 3000), "subject")
        val store = FakeStore(first)
        val owner = MutableStateFlow<String?>("other-subject")
        val accepted = mutableSetOf<String>()
        val sent = mutableListOf<String>()
        fun worker() = backgroundScope.launch {
            drainPersonalTurns(store, owner) { turn ->
                sent += turn.requestId
                accepted.add(turn.requestId)
                sent.size != 1
            }
        }
        var job = worker()
        runCurrent()
        assertTrue(sent.isEmpty())
        owner.value = "subject"
        runCurrent()
        assertEquals(1, sent.size)
        job.cancel()
        val secondUser = PersonalMessage("u2", "user", "第二轮", 5000, handled = false)
        store.update {
            completePersonalTurn(it.copy(messages = it.messages + secondUser), listOf(secondUser),
                PersonalMessage("b", "assistant", "二", 6000), "subject")
        }
        job = worker()
        advanceTimeBy(3000)
        runCurrent()
        assertEquals(3, sent.size)
        assertEquals(sent[0], sent[1])
        assertNotEquals(sent[1], sent[2])
        assertEquals(2, accepted.size)
        assertTrue(store.state.value.turnOutbox.isEmpty())
        job.cancel()
    }

    @Test fun personalAgentPostsOnlyCompletedNaturalLanguageBatches() = runTest {
        val store = FakeStore(PersonalState())
        val model = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 8192, reasoning = false)
            var first = true
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                assertTrue("远端的偏好" in system)
                assertTrue(tools.any { it.name == "recall_history" && "服务端" in it.description })
                return if (first) {
                    first = false
                    ModelReply(listOf(Part.ToolCall("recall-1", "recall_history", """{"query":"周四"}""")), StopReason.ToolUse, null)
                } else {
                    assertTrue(messages.last().parts.any { it is Part.ToolResult && "模型内部结果" in it.content })
                    ModelReply(listOf(Part.Text("你喜欢周四上午。")), StopReason.EndTurn, null)
                }
            }
        }
        val actions = object : PersonalActions {
            override fun start(conversationId: String, goal: String) = error("unexpected task")
            override fun revise(conversationId: String, instruction: String) = error("unexpected task")
            override fun cancel(conversationId: String) = error("unexpected task")
            override fun remember(text: String, quote: String) = error("local memory write")
            override fun memory() = error("local memory read")
        }
        val memory = object : PersonalMemory {
            override suspend fun open() = "远端的偏好"
            override suspend fun remember(text: String, users: List<PersonalMessage>) = error("unexpected write")
            override suspend fun recall(query: String): String {
                assertEquals("周四", query)
                return "模型内部结果"
            }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, actions, serverMemory = memory, turnOwner = { "subject" })
        agent.send("你记得我喜欢周四吗？")
        runCurrent()
        val turn = store.state.value.turnOutbox.single()
        assertEquals(listOf("你记得我喜欢周四吗？", "你喜欢周四上午。"), turn.parts.map { it.text })
        assertTrue(store.state.value.messages.all { it.handled })
    }

    private class FakeStore(initial: PersonalState) : PersonalStore {
        override val state = MutableStateFlow(initial)
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }
}
