package com.superline.core.inbox

import com.superline.core.personal.PersonalPromptContext
import com.superline.core.personal.PersonalServerTime
import com.superline.core.personal.PersonalToolRegistry
import com.wangzan101.mika.core.cap.mcp.mcpToolDescriptor
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import java.time.OffsetDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class InboxConsumerTest {
    private val patient = "P000043"
    private val timestamp = "2026-11-20T08:30:00+08:00"
    private val speak = "化验报告已经出来了。"
    private val hint = "查询这次化验结果。"
    private fun row(id: Long, kind: String = "lab_result", background: String = hint) =
        """{"id":$id,"created_at":"$timestamp","kind":"$kind","speak":"$speak","prompt_hint":"$background","card":"card_a1b2c3d4e5f6","priority":"normal"}"""
    private fun page(vararg rows: String) = InboxPage.decode(Json.parseToJsonElement(
        """{"server_time":"$timestamp","messages":[${rows.joinToString(",")}]}"""
    ).jsonObject)
    private fun message(id: Long, kind: String = "lab_result") = page(row(id, kind)).messages.single().decode()

    @Test fun ordersBatchesRetriesLostAckAndStopsBeforeMalformedRows() = runTest {
        val disk = Disk()
        var store = disk.open()
        val sentAcks = mutableListOf<Long>()
        val starts = mutableListOf<Long>()
        var loseOnce = true
        var batch = page(row(17), row(12), row(12))
        val worker = InboxConsumer(
            cursor = { store.state.value.inbox },
            fetch = { since -> starts += since; batch },
            accept = { m -> store.update { it.acceptInbox(patient, m) } },
            ack = { id ->
                sentAcks += id
                if (id == 12L && loseOnce) { loseOnce = false; throw java.io.IOException() }
            },
            acked = { id -> store.update { it.copy(inbox = it.inbox.acknowledge(id)) } },
        )
        worker.poll()
        assertEquals(listOf(12L, 17L), store.state.value.inbox.pendingAcks)
        assertEquals(listOf("inbox:12", "inbox:17"), store.state.value.messages.map { it.id })
        store = disk.open()
        batch = page(row(17), row(20, "invalid"), row(22))
        try { worker.poll(); fail("Expected malformed row") } catch (_: IllegalArgumentException) {}
        assertEquals(listOf(12L), store.state.value.inbox.pendingAcks)
        assertEquals(17L, store.state.value.inbox.cursor)
        batch = page(row(20), row(22))
        worker.poll()
        assertEquals(listOf(0L, 17L, 17L), starts)
        assertEquals(listOf(12L, 17L, 12L), sentAcks)
        assertEquals(listOf("inbox:12", "inbox:17", "inbox:20", "inbox:22"), store.state.value.messages.map { it.id })
        batch = page()
        worker.poll()
        assertTrue(store.state.value.inbox.pendingAcks.isEmpty())
    }

    @Test fun expeditesAfterNetworkFailureAndCancelsDuringLongPoll() = runTest {
        val outage = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        val store = Disk().open()
        var calls = 0
        val worker = InboxConsumer(
            cursor = { store.state.value.inbox },
            fetch = {
                when (++calls) {
                    1 -> { outage.complete(Unit); throw java.io.IOException() }
                    2 -> page(row(77))
                    else -> { waiting.complete(Unit); awaitCancellation() }
                }
            },
            accept = { m -> store.update { it.acceptInbox(patient, m) } },
            ack = {},
            acked = { id -> store.update { it.copy(inbox = it.inbox.acknowledge(id)) } },
        )
        val job = launch { worker.run() }
        outage.await()
        worker.expedite()
        withTimeout(100) { waiting.await() }
        job.cancelAndJoin()
        assertEquals("inbox:77", store.state.value.messages.single().id)
        assertEquals(77L, store.state.value.inbox.cursor)
        assertTrue(store.state.value.inbox.pendingAcks.isEmpty())
    }

    @Test fun restartBeforeSaveAfterSaveAndDuringContinuationStillCommitsOneAssistantReply() = runTest {
        val disk = Disk()
        var store = disk.open()
        disk.failNext = true
        try { store.update { it.acceptInbox(patient, message(77)) }; fail("Expected storage failure") }
        catch (_: java.io.IOException) {}
        store = disk.open()
        assertTrue(store.state.value.messages.isEmpty())
        store.update { it.acceptInbox(patient, message(77)) }
        store = disk.open()
        assertEquals(listOf(77L), store.state.value.inbox.pendingAcks)
        assertEquals("card_a1b2c3d4e5f6", store.state.value.messages.single().cardId)

        val inFlight = CompletableDeferred<Unit>()
        val firstScope = CoroutineScope(coroutineContext + SupervisorJob())
        createAgent(store, firstScope) { _, _, _ -> inFlight.complete(Unit); awaitCancellation() }
        inFlight.await()
        firstScope.coroutineContext[Job]?.cancelAndJoin()
        store = disk.open()
        assertEquals(InboxStage.IN_FLIGHT, store.state.value.inbox.followups.single().stage)
        val secondScope = CoroutineScope(coroutineContext + SupervisorJob())
        val second = createAgent(store, secondScope) { prompt, messages, tools ->
            assertFalse(prompt.contains(hint))
            assertFalse(prompt.contains("77"))
            assertTrue(tools.isEmpty())
            // The shown message and hint are part of the labelled internal data message.
            assertEquals(listOf(Role.User), messages.map { it.role })
            val data = (messages.single().parts.single() as Part.Text).text
            assertTrue(data.startsWith(INBOX_TRIGGER))
            assertTrue(data.contains(hint) && data.contains("77"))
            listOf(Part.Text("复查说明。"))
        }
        try {
            second.receiveInbox(patient, message(77))
            withTimeout(1000) { store.state.first { it.inbox.followups.isEmpty() } }
            assertEquals(listOf("inbox:77", "inbox:77:reply"), disk.open().state.value.messages.map { it.id })
        } finally { secondScope.coroutineContext[Job]?.cancelAndJoin() }
        val thirdScope = CoroutineScope(coroutineContext + SupervisorJob())
        val recovered = disk.open()
        createAgent(recovered, thirdScope) { _, _, _ -> error("Unexpected replay") }
        yield()
        thirdScope.coroutineContext[Job]?.cancelAndJoin()
        assertEquals(2, recovered.state.value.messages.size)
        assertEquals("复查说明。", recovered.state.value.messages.last().text)
        assertTrue(recovered.state.value.turnOutbox.isEmpty())
    }

    @Test fun defersFollowupWhileDraftingAndKeepsUserTurnSeparate() = runTest {
        val store = Disk().open()
        val calls = mutableListOf<String>()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val agent = createAgent(store, scope, PersonWithGreeting) { _, messages, tools ->
            if (((messages.last().parts.singleOrNull() as? Part.Text)?.text).orEmpty().startsWith(INBOX_TRIGGER)) {
                assertTrue(tools.isEmpty())
                calls += "inbox"
                listOf(Part.Text("结果说明。"))
            } else {
                assertEquals("今天好", (messages.last().parts.single() as Part.Text).text)
                assertTrue(tools.any { it.name == "delegate_task" })
                calls += "user"
                listOf(Part.Text("周叔好。"))
            }
        }
        try {
            agent.deferInbox(true)
            agent.receiveInbox(patient, message(40, "greeting"))
            agent.receiveInbox(patient, message(41))
            agent.send("今天好")
            yield()
            assertEquals(listOf("user"), calls)
            agent.deferInbox(false)
            withTimeout(1000) { store.state.first { it.inbox.followups.isEmpty() } }
            assertEquals(listOf("user", "inbox"), calls)
            val turns = store.state.value.turnOutbox
            val parts = turns.single().parts
            assertEquals(listOf("今天好", "周叔好。"), parts.map { it.text })
            assertEquals(List(2) { "2026-11-20T08:30:00+08:00" }, parts.map { it.ts })
            assertEquals("结果说明。", store.state.value.messages.last().text)
            assertEquals(1, store.state.value.messages.count { it.role == "user" })
            assertEquals(1, store.state.value.messages.count { it.text == PersonWithGreeting.greeting })
            assertFalse(store.state.value.messages.any { it.id == "inbox:40" || it.text == hint })
        } finally { scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    @Test fun continuationExcludesCredentialsAndRejectsAProtectedCall() = runTest {
        val token = "cfm_" + "K".repeat(32)
        val store = Disk().open()
        val event = message(79).copy(speak = "$speak $token", hint = "$hint $token")
        var requests = 0
        val registry = PersonalToolRegistry {
            val tool = mcpToolDescriptor(Json.parseToJsonElement(
                """{"name":"trial_match_start","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true,"x-superline-confirm":true}}"""
            ).jsonObject)
            PersonalToolRegistry.snapshot("superline", listOf(tool), emptySet(), null, true) { _, _, _ ->
                error("Unexpected protected dispatch")
            }
        }
        val agent = createAgent(store, backgroundScope, registry = registry) { prompt, history, tools ->
            assertFalse(token in prompt || token in history.toString())
            assertTrue(tools.none { it.name == "trial_match_start" })
            if (++requests == 1) listOf(Part.ToolCall("attempt", "trial_match_start", """{"trial_id":"SLT-0007"}"""))
            else {
                assertTrue((history.last().parts.single() as Part.ToolResult).isError)
                listOf(Part.Text("这项操作需要本人确认。"))
            }
        }
        agent.receiveInbox(patient, event)
        withTimeout(1000) { store.state.first { it.inbox.followups.isEmpty() } }
        assertEquals(2, requests)
        assertFalse(token in Json.encodeToString(store.state.value))
        assertEquals("这项操作需要本人确认。", store.state.value.messages.last().text)
        assertTrue(store.state.value.turnOutbox.isEmpty())
    }

    @Test fun continuationEndsWithAnInternalUserTurnWhenToolsAreOffered() = runTest {
        val store = Disk().open()
        val registry = PersonalToolRegistry {
            val tool = mcpToolDescriptor(Json.parseToJsonElement(
                """{"name":"ledger_query","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}"""
            ).jsonObject)
            PersonalToolRegistry.snapshot("superline", listOf(tool), emptySet(), null, true) { _, _, _ ->
                error("Unexpected read")
            }
        }
        val seen = mutableListOf<Message>()
        val agent = createAgent(store, backgroundScope, PersonWithGreeting, registry) { _, history, tools ->
            assertTrue(tools.any { it.name == "ledger_query" })
            seen += history.last()
            listOf(Part.Text("我帮你看了看这条消息。"))
        }
        agent.receiveInbox(patient, message(81))
        withTimeout(1000) { store.state.first { it.inbox.followups.isEmpty() } }
        // A provider rejects tools after a trailing assistant message; the closing turn is labelled internal.
        val last = seen.single()
        assertEquals(Role.User, last.role)
        assertTrue((last.parts.single() as Part.Text).text.startsWith(INBOX_TRIGGER))
        assertTrue(store.state.value.messages.none { it.role == "user" })
    }

    private fun createAgent(
        store: PersonalStore, scope: CoroutineScope, context: PersonalPromptContext? = null,
        registry: PersonalToolRegistry? = null,
        answer: suspend (String, List<Message>, List<ToolSpec>) -> List<Part>,
    ): PersonalAgent = PersonalAgent(store, scope, { object : ChatModel {
        override val capabilities = Capabilities(true, false, 32_768, false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
            ModelReply(answer(system, messages, tools), StopReason.EndTurn, null)
    } }, object : PersonalActions {
        override fun start(conversationId: String, goal: String) = error("Unexpected task")
        override fun revise(conversationId: String, instruction: String) = error("Unexpected task")
        override fun cancel(conversationId: String) = error("Unexpected task")
        override fun remember(text: String, quote: String) = error("Unexpected write")
        override fun memory() = ""
    }, promptContext = context, turnOwner = { patient }, toolRegistry = registry)

    private class Disk {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private var bytes: String? = null
        var failNext = false
        fun open(): PersonalStore = object : PersonalStore {
            override val state = MutableStateFlow(bytes?.let { decodePersonalState(json, it) } ?: PersonalState())
            override fun update(change: (PersonalState) -> PersonalState) {
                val value = change(state.value)
                if (value == state.value) return
                if (failNext) { failNext = false; throw java.io.IOException() }
                bytes = json.encodeToString(value)
                state.value = value
            }
        }
    }

    companion object {
        private val PersonWithGreeting = PersonalPromptContext("你叫 SuperLine。", "周叔，我是 SuperLine。") {
            val serverAt = OffsetDateTime.parse("2026-11-20T08:30:00+08:00")
            PersonalServerTime(serverAt.toLocalDate(), "2026-11-20", serverAt)
        }
    }
}
