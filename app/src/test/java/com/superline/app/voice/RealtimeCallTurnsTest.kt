package com.superline.app.voice

import com.superline.core.personal.RealtimeCallTurns
import com.wangzan101.mika.core.personal.PersonalActions
import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.core.personal.PersonalStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The call's tools and transcript in the personal conversation (core's PersonalAgent, as the app uses it). */
class RealtimeCallTurnsTest {
    private class Store(initial: PersonalState = PersonalState()) : PersonalStore {
        override val state = MutableStateFlow(initial)
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private class Actions : PersonalActions {
        /** goal, title, brief */
        val started = mutableListOf<Triple<String, String, String?>>()
        val answers = mutableListOf<Pair<String, String>>()
        override fun start(conversationId: String, goal: String) { started += Triple(goal, "", null) }
        override fun start(conversationId: String, goal: String, title: String, brief: String?) { started += Triple(goal, title, brief) }
        override fun revise(conversationId: String, instruction: String) = "补充已交给原任务。"
        override suspend fun answer(conversationId: String, requestId: String, text: String): Boolean {
            answers += requestId to text
            return true
        }
        override fun cancel(conversationId: String) = "已请求停止，等待执行服务交代当前进展。"
        override fun remember(text: String, quote: String) = "已保存"
        override fun memory() = ""
    }

    private val reply = Json.parseToJsonElement("""
        {"call":{"id":"rtc_9","model":"m","started_at":"2026-12-02T10:00:00+08:00","ended_at":"2026-12-02T10:03:00+08:00",
         "status":"ended","outcome":"hangup","turns":[
          {"role":"user","text":"帮我记一下今天体重七十公斤","at":"2026-12-02T10:00:05+08:00"},
          {"role":"tool","name":"ledger_add","side":"server","ok":true,"summary":"已记：体重 70 kg（12-02）。","at":"2026-12-02T10:00:07+08:00"},
          {"role":"assistant","text":"记好了，七十公斤。","at":"2026-12-02T10:00:08+08:00","interrupted":false},
          {"role":"tool","name":"delegate_task","side":"phone","ok":true,"summary":"","at":"2026-12-02T10:00:20+08:00"},
          {"role":"tool","name":"web_search","side":"server","ok":false,"summary":"现在查不到","at":"2026-12-02T10:00:30+08:00"},
          {"role":"later_kind","text":"?"},
          {"role":"assistant","text":"我去手机上看看。","at":"2026-12-02T10:00:21+08:00"}]}}
    """).jsonObject

    @Test fun turnsKeepTheirPlaceAndOnlyWordsAndServerSummariesAreWritten() {
        val record = RealtimeCallTurns.parse(reply, "rtc_9")!!
        assertTrue(record.ended)
        assertEquals(listOf(0, 1, 2, 3, 4, 6), record.turns.map { it.index })
        assertNull(RealtimeCallTurns.parse(reply, "rtc_other"))
        val messages = RealtimeCallTurns.messages("rtc_9", record, 1_000_000L, maskSecrets = true)
        assertEquals(listOf("call:rtc_9:0", "call:rtc_9:1", "call:rtc_9:2", "call:rtc_9:6"), messages.map { it.id })
        assertEquals(listOf("user", "system", "assistant", "assistant"), messages.map { it.role })
        assertEquals(RealtimeCallTurns.TOOL_ENTRY, messages[1].systemType)
        assertEquals("已记：体重 70 kg（12-02）。", messages[1].text)
        // The phone's clock from the call's start, never earlier than the turn before.
        assertEquals(listOf(1_005_000L, 1_007_000L, 1_008_000L, 1_030_000L), messages.map { it.at })
        assertTrue(messages.all { it.handled })
    }

    @Test fun aCallIsWrittenOnceWhereItHappenedAndOwesNoReply() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val before = PersonalMessage("m1", "user", "早", 900_000L)
            val card = PersonalMessage("m2", "task", "查安卓版本", 1_020_000L, taskId = "t1")
            val store = Store(PersonalState(messages = listOf(before, card)))
            val agent = PersonalAgent(store, scope, { null }, Actions(), managedTasks = true)
            val record = RealtimeCallTurns.parse(reply, "rtc_9")!!
            assertEquals(4, agent.recordCallTurns(record, 1_000_000L))
            assertEquals(listOf("m1", "call:rtc_9:0", "call:rtc_9:1", "call:rtc_9:2", "call:rtc_9:6", "m2"),
                store.state.value.messages.map { it.id })
            // Fetched again (a retry, the next launch): nothing twice.
            assertEquals(0, agent.recordCallTurns(record, 1_000_000L))
            assertEquals(6, store.state.value.messages.size)
            assertTrue(store.state.value.messages.all { it.handled })
            assertTrue(store.state.value.turnOutbox.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun phoneToolsRunAsInTheChatWithTheWordsOfTheirTurn() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = Store()
            val actions = Actions()
            val agent = PersonalAgent(store, scope, { null }, actions, managedTasks = true)
            val args = """{"title":"查安卓版本","goal":"看看这台手机的安卓版本","server_followup":"记进病程"}"""
            fun taskId(result: String) = Json.parseToJsonElement(result).jsonObject.getValue("task_id").jsonPrimitive.content
            val first = taskId(agent.callTool("delegate_task", args, "帮我看看手机是安卓几", "call:rtc_1:turn1"))
            // Asked twice in one turn: one task.
            assertEquals(first, taskId(agent.callTool("delegate_task", args, "帮我看看手机是安卓几", "call:rtc_1:turn1")))
            val (goal, title, brief) = actions.started.single()
            assertEquals("看看这台手机的安卓版本", goal)
            assertEquals("查安卓版本", title)
            assertTrue(brief!!.contains("帮我看看手机是安卓几"))
            val task = store.state.value.tasks.single()
            assertNull(task.serverFollowup)
            assertEquals("call:rtc_1:turn1", task.sourceId)
            // The task asks; the person's words of a later turn are the answer.
            store.update { s -> s.copy(tasks = s.tasks.map { it.copy(status = "needs_you", inputRequestId = "q1") }) }
            val answered = agent.callTool("answer_task", """{"task_id":"$first","request_id":"q1"}""", "用工作那个账号", "call:rtc_1:turn2")
            assertTrue(answered, answered.contains("原话已交给"))
            assertEquals(listOf("q1" to "用工作那个账号"), actions.answers)
            // No words heard: nothing is passed on as an answer.
            assertTrue(agent.callTool("answer_task", """{"task_id":"$first","request_id":"q1"}""", " ", "call:rtc_1:turn3").contains("error"))
            assertTrue(agent.callTool("revise_task", """{"task_id":"$first","instruction":"顺便看看系统更新"}""", "顺便看看系统更新", "call:rtc_1:turn4")
                .contains("补充已交给原任务"))
            // Only the phone's own tools, with JSON arguments.
            assertTrue(agent.callTool("remember", """{"text":"x"}""", "记住这个", "call:rtc_1:turn5").contains("error"))
            assertTrue(agent.callTool("delegate_task", "not json", "x", "call:rtc_1:turn6").contains("error"))
            assertEquals(setOf("delegate_task", "revise_task", "cancel_task", "answer_task"), PersonalAgent.CALL_TOOL_NAMES)
        } finally {
            scope.cancel()
        }
    }

    @Test fun theBoardNamesTheTasksTheCallMayRefer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = Store()
            val agent = PersonalAgent(store, scope, { null }, Actions(), managedTasks = true)
            assertEquals("", agent.callBoard())
            agent.callTool("delegate_task", """{"title":"查安卓版本","goal":"看看安卓版本"}""", "看看安卓版本", "call:rtc_1:turn1")
            val board = agent.callBoard()
            assertTrue(board, board.contains(store.state.value.tasks.single().id) && board.contains("查安卓版本"))
        } finally {
            scope.cancel()
        }
    }
}
