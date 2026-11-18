package com.superline.core.personal

import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test


@OptIn(ExperimentalCoroutinesApi::class)
class PromptClockTest {
    @Test fun personalTaskAndContinuationUseTheLatestServerDateWithoutADeviceFallback() = runTest {
        val dates = listOf("2026-11-18", "2026-11-20", null).map { date ->
            date?.let { PersonalServerTime(java.time.LocalDate.parse(it), "本轮服务端日期：$it") }
        }.iterator()
        val prompts = mutableListOf<String>()
        val taskPrompts = mutableListOf<String>()
        val context = PersonalPromptContext("你叫小茵，称呼患者周叔。", "周叔，我是小茵。", dates::next)
        val store = object : PersonalStore {
            override val state = MutableStateFlow(PersonalState())
            override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
        }
        val actions = object : PersonalActions {
            override fun start(conversationId: String, goal: String) = Unit
            override fun revise(conversationId: String, instruction: String) = ""
            override fun cancel(conversationId: String) = ""
            override fun remember(text: String, quote: String) = ""
            override fun memory() = ""
        }
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                prompts += system
                return ModelReply(listOf(Part.Text("我是小茵")), StopReason.EndTurn, null)
            }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, actions, { 0L }, promptContext = context)
        listOf("今天是哪天？", "继续说", "今天是哪天？").forEach {
            agent.send(it)
            runCurrent()
        }
        assertTrue(store.state.value.greetingShown)
        assertEquals("周叔，我是小茵。", store.state.value.messages.first().text)
        assertEquals(3, prompts.size)
        val supplied = listOf("本轮服务端日期：2026-11-18", "本轮服务端日期：2026-11-20", PersonalPromptContext.DATE_UNAVAILABLE)
        val taskModel = object : ChatModel by model {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                taskPrompts += messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                return ModelReply(listOf(Part.Text("办好了")), StopReason.EndTurn, null)
            }
        }
        for (line in supplied) {
            AgentLoop(
                taskModel, toolDispatcher(FakeScreen(), false), context.identity, clock = { 0L },
                promptTime = { line },
            ).run("检查时间")
        }
        for (index in supplied.indices) {
            assertTrue(prompts[index].contains(supplied[index]))
            assertTrue(taskPrompts[index].contains(supplied[index]))
            assertFalse(taskPrompts[index].contains("1970"))
            assertFalse(prompts[index].contains("当前当地时间"))
        }
        assertEquals(1, store.state.value.messages.count { it.text == "周叔，我是小茵。" })
    }
}
