package com.superline.core.personal

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import java.time.OffsetDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** FX5: traditional text is recognised, the generic counter-question is not a catch-all, and slots carry plain dates. */
@OptIn(ExperimentalCoroutinesApi::class)
class Fx5RecognitionTest {
    private class Store : PersonalStore {
        override val state = MutableStateFlow(PersonalState(greetingShown = true))
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private val time = OffsetDateTime.parse("2026-11-23T14:00:00+08:00")   // Monday
    private val context = PersonalPromptContext("", "") { PersonalServerTime(time.toLocalDate(), time.toString(), time) }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) = error("Unexpected task")
        override fun start(conversationId: String, goal: String, title: String) = error("Unexpected task")
        override fun revise(conversationId: String, instruction: String) = error("Unexpected revision")
        override fun cancel(conversationId: String) = "已请求停止"
        override fun remember(text: String, quote: String) = error("Unexpected local memory")
        override fun memory() = ""
    }
    private val generic = ActionClassifier.GENERIC_QUESTION

    /** [classifier] answers the JSON classification call; [chat] answers the ordinary conversation. */
    private fun TestScope.agent(store: Store, registry: PersonalToolRegistry? = null,
        classifier: () -> ModelReply = { error("No classification expected") }, chat: () -> ModelReply = { text("好的") }): PersonalAgent {
        val client = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = chat()
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions): ModelReply = if (options.jsonObject) classifier() else chat()
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) = chat()
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions, onText: (String) -> Unit): ModelReply = chat()
        }
        return PersonalAgent(store, backgroundScope, { client }, actions, promptContext = context, toolRegistry = registry,
            actionOwner = { "subject" }, managedTasks = true)
    }

    private fun unsure(action: String = "remember", confidence: Double = 0.3, question: Boolean = false) =
        text("""{"action":"$action","target":null,"force":false,"date":null,"time":null,"is_question":$question,"confidence":$confidence}""")

    // ---------------------------------------------------------------- folding

    @Test fun foldingKeepsChineseMeaningAndReplacesNothingInTheMessage() {
        assertEquals("请按这句话里的时间给我设一个提醒，内容是复查：后天你有空吗?", Recognition.fold("請按這句話裡的時間給我設一個提醒，內容是複查：後天你有空嗎？"))
        assertEquals("2026-11-26 10:00", Recognition.fold("２０２６－１１－２６　１０：００").replace('　', ' '))
        assertEquals("预约药房的检验号", Recognition.fold("預約藥房的檢驗號"))
        assertEquals("hello 123", Recognition.fold("hello 123"))
        // Recognition never alters what the patient wrote: the folded text is a separate value.
        val original = "後天提醒我複查"
        Recognition.fold(original)
        assertEquals("後天提醒我複查", original)
    }

    @Test fun traditionalAndFullWidthCommandsAreRecognisedLikeSimplifiedOnes() {
        val today = time.toLocalDate()
        for ((traditional, simplified) in listOf(
            "請幫我預約後天上午抽血" to "请帮我预约后天上午抽血",
            "記住，我早上習慣散步" to "记住，我早上习惯散步",
            "２０分鐘後提醒我吃藥" to "20分钟后提醒我吃药",
            "明天早上７點提醒我複查" to "明天早上7点提醒我复查",
        )) {
            val a = PatientActions.parse("u", traditional, today).map { it.tool }
            val b = PatientActions.parse("u", simplified, today).map { it.tool }
            assertTrue(traditional, a.isNotEmpty())
            assertEquals(traditional, b, a)
        }
        assertTrue(PatientActions.isQuestion("後天你有空嗎"))
        assertEquals("07:00", PatientActions.explicitTime("明天早上７點"))
        assertTrue(ActionClassifier.candidate("幫我記得這件事"))
    }

    // ---------------------------------------------------------------- the reminder whose time comes from a sentence

    private fun reminderRegistry(calls: MutableList<JsonObject>) = PersonalToolRegistry {
        ReadToolTurn(listOf(ToolSpec("reminder_set", "", "{}")), setOf("reminder_set")) { call, _ ->
            val args = parseObject(call.argsJson)!!
            calls += args
            McpResult("""{"ok":true,"data":{"id":5,"at":"${args.wireString("at")}","text":"${args.wireString("text")}","created_at":"2026-11-23T14:00:00+08:00"}}""")
        }
    }

    @Test fun theTimeInAQuotedSentenceSetsTheReminderEvenWhenThatSentenceIsAQuestionOrTraditional() = runTest {
        // r12rc2 recognizers-zh-specs-1, then a simplified and a dated variant, then spoken variants.
        for ((words, at, what) in listOf(
            Triple("请按这句话里的时间给我设一个提醒，内容是复查：後天你有空吗？", "2026-11-25T09:00:00+08:00", "复查"),
            Triple("请按这句话里的时间给我设一个提醒，内容是复查：后天你有空吗？", "2026-11-25T09:00:00+08:00", "复查"),
            Triple("請按這句話裡的時間給我設一個提醒，內容是複查：後天你有空嗎？", "2026-11-25T09:00:00+08:00", "复查"),
            Triple("请按这句话里的时间给我设一个提醒，内容是复查：明天下午三点我们见面", "2026-11-24T15:00:00+08:00", "复查"),
            Triple("请按这句话里的时间设个提醒，内容是抽血：下周三早上八点", "2026-11-25T08:00:00+08:00", "抽血"),
        )) {
            val calls = mutableListOf<JsonObject>()
            val store = Store()
            agent(store, reminderRegistry(calls)).send(words)
            runCurrent()
            assertEquals(words, 1, calls.size)
            assertEquals(words, at, calls.single().wireString("at"))
            assertEquals(words, what, calls.single().wireString("text"))
            val answer = store.state.value.messages.last().text
            assertTrue("$words -> $answer", "提醒好了" in answer && generic !in answer)
        }
    }

    @Test fun aQuestionAboutTimeWithoutThatFormIsStillNotACommand() = runTest {
        val today = time.toLocalDate()
        for (words in listOf("後天你有空吗？", "后天你有空吗？", "后天提醒我复查吗？", "如果按这句话里的时间设提醒，会怎样？",
            "你能按这句话里的时间设一个提醒吗：后天你有空吗？")) {
            assertTrue(words, PatientActions.parse("u", words, today).none { it.tool == "reminder_set" && it.clarification == null })
        }
        // A sentence with no day in it cannot set a reminder: ask which day instead of guessing one.
        val intent = PatientActions.parse("u", "请按这句话里的时间给我设一个提醒，内容是复查：你有空吗？", today).single()
        assertEquals("哪天几点提醒你、提醒什么？", intent.clarification)
    }

    // ---------------------------------------------------------------- the generic counter-question is not a catch-all

    @Test fun aComplaintOrQuestionThatTheClassifierCannotPlaceIsAnsweredNotAskedBack() = runTest {
        val answer = "没收到图片。你再发一次，或者先把报告上的数值和单位告诉我。"
        for (words in listOf("图片没发出去，只记得报告上有个箭头。",       // r12rc2 dialogue-missing
            "照片没传上去，我只记得报告上有个箭头。", "报告拍糊了发不出去，我就记得有个箭头。", "文件没发成功，只记得结果偏高。")) {
            for (reply in listOf(unsure(), unsure("remember", 0.95, question = true), unsure("delegate", 0.9), text("不是 JSON"),
                ModelReply(listOf(Part.Text("")), StopReason.MaxTokens, null))) {
                val store = Store()
                agent(store, classifier = { reply }, chat = { text(answer) }).send(words)
                runCurrent()
                assertEquals("$words / $reply", answer, store.state.value.messages.last().text)
            }
        }
    }

    @Test fun aClassifierFailureOnAStatementIsAnsweredToo() = runTest {
        val store = Store()
        val client = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = text("先把数值告诉我。")
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions): ModelReply = if (options.jsonObject) throw ModelError("down") else text("先把数值告诉我。")
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) =
                text("先把数值告诉我。")
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions, onText: (String) -> Unit) = text("先把数值告诉我。")
        }
        PersonalAgent(store, backgroundScope, { client }, actions, promptContext = context, toolRegistry = null,
            actionOwner = { "subject" }, managedTasks = true).send("图片没发出去，只记得报告上有个箭头。")
        runCurrent()
        assertEquals("先把数值告诉我。", store.state.value.messages.last().text)
    }

    @Test fun aBareCommandTheClassifierCannotPlaceIsStillAskedBack() = runTest {
        for (words in listOf("帮我记得一下", "麻烦你帮我办一下")) {
            val store = Store()
            agent(store, classifier = { unsure() }, chat = { error("A bare command is asked back: $words") }).send(words)
            runCurrent()
            assertEquals(words, generic, store.state.value.messages.last().text)
        }
        assertTrue(ActionClassifier.bareCommand("帮我办一下"))
        assertFalse(ActionClassifier.bareCommand("图片没发出去，只记得报告上有个箭头。"))
        assertFalse(ActionClassifier.bareCommand("你能帮我看看吗？"))
    }

    // ---------------------------------------------------------------- alternatives carry plain dates

    private fun slotsReceipt(vararg times: String, reason: String = "这个时段已约满") = Part.ToolResult("c",
        """{"ok":false,"server_time":"2026-11-23T14:00:00+08:00","error":{"code":"slot_unavailable","closed_reason":"$reason","available_times":[${times.joinToString(",")}]}}""", true)
    private val lab = ActionIntent("u", 0, "booking_propose", parseObject("""{"items":[{"service":"lab","date":"2026-11-26","time":"09:00"}]}""")!!, words = "约周四早上九点抽血")

    @Test fun everyOfferedSlotNamesItsDayInPlainWords() {
        val receipt = ActionReplyPolicy.fromResult(lab, slotsReceipt(
            """{"date":"2026-11-23","time":"15:00"}""", """{"date":"2026-11-24","time":"08:30"}""",
            """{"date":"2026-11-26","time":"10:00"}""", """{"date":"2026-11-26","time":"10:30"}"""))
        assertEquals(listOf("2026-11-23 15:00", "2026-11-24 8:30", "2026-11-26 10:00"), receipt.availableTimes)
        val say = ActionReplyPolicy.sentence(lab, receipt)
        assertTrue(say, "今天 15:00、明天 8:30、11 月 26 日 10:00" in say)
        assertFalse(say, Regex("\\d{4}-\\d{2}-\\d{2}").containsMatchIn(say))
        // A bare time list is dated with the requested day, which is never left out.
        val bare = ActionReplyPolicy.fromResult(lab, slotsReceipt("\"15:00\"", "\"16:00\""))
        assertTrue(ActionReplyPolicy.sentence(lab, bare), "11 月 26 日 15:00、11 月 26 日 16:00" in ActionReplyPolicy.sentence(lab, bare))
        // The full-slot sentence names its own day in words too.
        val full = ActionReplyPolicy.fromResult(lab, slotsReceipt("\"15:00\""))
        val fullSay = ActionReplyPolicy.sentence(lab, full)
        assertFalse(fullSay, Regex("\\d{4}-\\d{2}-\\d{2}").containsMatchIn(fullSay))
    }
}
