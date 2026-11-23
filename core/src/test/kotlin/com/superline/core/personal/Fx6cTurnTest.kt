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

/**
 * FX6C (r12rc2 phone walk, shots 045/048/023): a booking is never asked about or reported on without the tools that do
 * it; a follow-up after a declined booking continues that booking; what a write recorded is said.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Fx6cTurnTest {
    private class Store : PersonalStore {
        override val state = MutableStateFlow(PersonalState(greetingShown = true))
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    // Monday 2026-11-23, as in the walk; "周二" is 2026-11-24 and "下周二" 2026-12-01.
    private val time = OffsetDateTime.parse("2026-11-23T20:50:00+08:00")
    private val dated = PersonalPromptContext("", "") { PersonalServerTime(time.toLocalDate(), time.toString(), time) }
    private val undated = PersonalPromptContext("", "") { null }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("c-$name", name, args)), StopReason.ToolUse, null)
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) = Unit
        override fun revise(conversationId: String, instruction: String) = error("Unexpected revision")
        override fun cancel(conversationId: String) = "已请求停止"
        override fun remember(text: String, quote: String) = error("Unexpected local memory")
        override fun memory() = ""
    }

    private fun TestScope.agent(store: Store, registry: PersonalToolRegistry? = null, context: PersonalPromptContext = dated,
        reply: (List<ToolSpec>, List<Message>) -> ModelReply): PersonalAgent {
        val client = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = reply(tools, messages)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions) = reply(tools, messages)
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) =
                reply(tools, messages)
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions, onText: (String) -> Unit) = reply(tools, messages)
        }
        return PersonalAgent(store, backgroundScope, { client }, actions, promptContext = context, toolRegistry = registry,
            actionOwner = { "subject" }, managedTasks = true)
    }

    private fun registry(vararg specs: String, writes: Set<String> = emptySet(), calls: MutableList<Pair<String, JsonObject>>,
        answer: (String, JsonObject) -> String) = PersonalToolRegistry {
        ReadToolTurn(specs.map { ToolSpec(it, "", "{}") }, writes) { call, _ ->
            val args = parseObject(call.argsJson) ?: JsonObject(emptyMap())
            calls += call.name to args
            val body = answer(call.name, args)
            McpResult(body, parseObject(body)?.get("ok") == JsonPrimitive(false))
        }
    }

    private val clinicDay = """{"ok":true,"data":{"date":"2026-11-24","weekday":"周二","open":true,"services":{"clinic":{"open":true,
        "opens":"08:30","last_slot":"15:00","times":["08:30","09:00","09:30","10:00","10:30","14:00","14:30","15:00"]}},
        "available_times":{"clinic":["14:00","14:30"]}}}"""
    private val clinicRefusal = """{"ok":false,"error":{"code":"invalid_argument","message":"周二上午泌尿外科不出诊，没有号。",
        "closed_reason":"周二上午泌尿外科不出诊，没有号。","available_times":[{"date":"2026-11-24","time":"14:00"},{"date":"2026-11-24","time":"14:30"}]}}"""

    // ---------------------------------------------------------------- item 1: no booking question without a date to bind

    /** Shot 048, first turn: the server date was unavailable, the model asked "约11月24日…，对吧?" from a guessed date. */
    @Test fun withoutTheServerDateABookingIsNeitherGuessedNorAskedAbout() = runTest {
        for (words in listOf("替我约周二上午泌尿外科复诊，只看这个时段。",          // DV R4 / r11 tools-slot-full
            "帮我约明天上午抽血", "帮我约下周二上午的抽血和打针", "约周四上午打针", "帮我预约12月1日上午的复诊")) {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("sched_constraints", "booking_propose", writes = setOf("booking_propose"), calls = calls) { _, _ -> clinicDay }
            val store = Store()
            agent(store, registry, undated) { _, _ -> text("约11月24日周二上午泌尿外科复诊，对吧？") }.send(words)
            runCurrent()
            val answer = store.state.value.messages.last().text
            assertTrue(words, calls.isEmpty())
            assertFalse("$words -> $answer", "11月24日" in answer || answer.endsWith("？") || answer.endsWith("?"))
            assertTrue("$words -> $answer", "日期" in answer && "先不约" in answer)
            assertNull(words, store.state.value.messages.last().clarifiesMessage)
        }
    }

    private fun confirmed(question: String, request: String = "替我约周二上午泌尿外科复诊，只看这个时段。") = PersonalState(
        greetingShown = true,
        messages = listOf(
            PersonalMessage("u1", "user", request, 1, serverTime = time.toString()),
            PersonalMessage("a1", "assistant", question, 2, serverTime = time.toString(), clarifiesMessage = "u1",
                clarifiesTool = "booking_propose"),
        ),
    )

    /** Shot 048, second turn: "对" to the model's confirmation went to free chat and nothing was looked up. */
    @Test fun aYesToABookingConfirmationBooksWhatWasConfirmed() = runTest {
        for (yes in listOf("对", "对的", "是的", "嗯，对", "没错", "好的，就这样")) {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("sched_constraints", "booking_propose", writes = setOf("booking_propose"), calls = calls) { name, _ ->
                if (name == "sched_constraints") clinicDay else clinicRefusal
            }
            val store = Store()
            store.state.value = confirmed("约11月24日周二上午泌尿外科复诊，对吧？")
            agent(store, registry) { _, _ -> error("A confirmed half-day is bound without the model: $yes") }.send(yes)
            runCurrent()
            assertEquals(yes, listOf("sched_constraints", "booking_propose"), calls.map { it.first })
            val item = (calls.last().second["items"] as JsonArray).single() as JsonObject
            assertEquals(yes, listOf("clinic", "2026-11-24", "08:30"), listOf("service", "date", "time").map { item.wireString(it) })
            val answer = store.state.value.messages.last().text
            assertTrue("$yes -> $answer", "不出诊" in answer && "14:00" in answer && "约哪个" in answer)
        }
    }

    @Test fun aNoOrADifferentDateIsNotTakenAsTheConfirmation() = runTest {
        // "不对" is not a yes. A model guess that contradicts the request ("11月25日" is not 周二) is not bound either.
        for ((answerWords, question) in listOf("不对" to "约11月24日周二上午泌尿外科复诊，对吧？", "不是" to "约11月24日周二上午泌尿外科复诊，对吧？",
            "对" to "约11月25日周三上午泌尿外科复诊，对吧？", "对" to "想约哪天几点？")) {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("sched_constraints", "booking_propose", writes = setOf("booking_propose"), calls = calls) { name, _ ->
                if (name == "sched_constraints") clinicDay else clinicRefusal
            }
            val store = Store()
            store.state.value = confirmed(question)
            agent(store, registry) { _, _ -> text("那你想约哪天？") }.send(answerWords)
            runCurrent()
            assertTrue("$answerWords / $question -> $calls", calls.none { it.first == "booking_propose" })
        }
    }

    /** The reply "我这边的排期查询没返回结果" came from a turn that called nothing. A lookup that did not happen is not reported. */
    @Test fun aLookupThatNeverHappenedIsNotReported() = runTest {
        for (draft in listOf("还没办成，我这边的排期查询没返回结果。再试一次，还是不行的话你直接打门诊电话约，别耽误。",
            "我查了一下，周二上午的号都满了。", "系统显示周二上午没有号了。", "刚帮你查过，排期上周二上午没有空位。",
            "查询结果是周二上午不出诊。")) {
            val store = Store()
            agent(store) { _, _ -> text(draft) }.send("周二上午泌尿外科是不是不出诊")
            runCurrent()
            val answer = store.state.value.messages.last().text
            assertFalse("$draft -> $answer", Regex("查询|没返回|查了|查过|系统显示|排期上|号都满").containsMatchIn(answer))
            assertTrue("$draft -> $answer", "没去查" in answer)
        }
        // Ordinary talk without a lookup claim, and a reply after a real lookup, are published as written. An opening
        // "我查了一下你的记录，" only frames an answer from the records already given; just that clause goes.
        val plain = "医院一般提前一周放号，周二上午的复诊可以早点约。"
        val store = Store()
        agent(store) { _, _ -> text(plain) }.send("一般提前多久能约上复诊")
        runCurrent()
        assertEquals(plain, store.state.value.messages.last().text)
        val framed = Store()
        agent(framed) { _, _ -> text("我查了一下你的记录，上次复查是 11 月 2 日。") }.send("上次复查是哪天？")
        runCurrent()
        assertEquals("上次复查是 11 月 2 日。", framed.state.value.messages.last().text)
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val registry = registry("sched_constraints", calls = calls) { _, _ -> clinicDay }
        var asked = 0
        val looked = Store()
        agent(looked, registry) { tools, _ ->
            if (asked++ == 0 && tools.any { it.name == "sched_constraints" }) call("sched_constraints", """{"date":"2026-11-24"}""")
            else text("查了一下，周二能约 14:00 和 14:30。")
        }.send("聊聊周二泌尿外科门诊的情况")
        runCurrent()
        assertEquals(listOf("sched_constraints"), calls.map { it.first })
        assertEquals("查了一下，周二能约 14:00 和 14:30。", looked.state.value.messages.last().text)
    }

    // ---------------------------------------------------------------- item 2: a follow-up after a declined booking continues it

    private val labDay = """{"ok":true,"data":{"date":"2026-12-01","weekday":"周二","open":true,"services":{"lab":{"open":true,"opens":"07:30",
        "last_slot":"16:00"},"inject":{"open":true,"opens":"08:00","last_slot":"16:30"}},
        "available_times":{"lab":["07:30","08:00","14:00"],"inject":["08:00","08:30","15:00"]}}}"""
    private val held = """{"ok":true,"data":{"proposal_id":"prop_0123456789ab","status":"held"}}"""

    private fun declined(request: String) = PersonalState(
        greetingShown = true,
        messages = listOf(
            PersonalMessage("u1", "user", request, 1, serverTime = time.toString()),
            PersonalMessage("a1", "assistant", "时间排好了，还没约上，等你确认。", 2, serverTime = time.toString(),
                cardIds = listOf("card-1")),
            // The reminder line that fired in between (shot 045).
            PersonalMessage("inbox:9", "assistant", "提醒：喝水", 3, serverTime = time.toString()),
        ),
    )

    /** Shot 045: "就约早上第一个号" after declining the card fell into "你想让我查什么，还是办什么事？". */
    @Test fun afterADeclinedBookingTheFollowUpBooksTheSameRequest() = runTest {
        for (follow in listOf("就约早上第一个号", "那就约早上第一个号", "约最早的号就行", "就约第一个号吧", "约早上第一个号")) {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("sched_constraints", "booking_propose", writes = setOf("booking_propose"), calls = calls) { name, _ ->
                if (name == "sched_constraints") labDay else held
            }
            val store = Store()
            store.state.value = declined("帮我约下周二上午的抽血和打针")
            agent(store, registry) { _, _ -> text("你想让我查什么，还是办什么事？") }.send(follow)
            runCurrent()
            assertEquals(follow, listOf("sched_constraints", "booking_propose"), calls.map { it.first })
            assertEquals(follow, "2026-12-01", calls.first().second.wireString("date"))
            val items = (calls.last().second["items"] as JsonArray).map { it as JsonObject }
            assertEquals(follow, listOf("lab 07:30", "inject 08:00"), items.map { it.wireString("service") + " " + it.wireString("time") })
            assertTrue(follow, items.all { it.wireString("date") == "2026-12-01" })
            assertFalse(follow, ActionClassifier.GENERIC_QUESTION in store.state.value.messages.last().text)
        }
    }

    @Test fun aFirstSlotWordWithoutAPriorBookingDoesNotBook() = runTest {
        for (prior in listOf("今天用了两片垫，夜里起了两次", "周二上午泌尿外科出诊吗？")) {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("sched_constraints", "booking_propose", writes = setOf("booking_propose"), calls = calls) { name, _ ->
                if (name == "sched_constraints") labDay else held
            }
            val store = Store()
            store.state.value = declined(prior)
            agent(store, registry) { _, _ -> text("你想约哪天的什么？") }.send("就约早上第一个号")
            runCurrent()
            assertTrue("$prior -> $calls", calls.none { it.first == "booking_propose" })
        }
    }

    // ---------------------------------------------------------------- item 4: what a write recorded is said

    /** Shot 023: "打卡：今天发高烧39度，还寒战" was recorded as a symptom, and the reply never said so. */
    @Test fun aRecordedSymptomIsToldAfterTheEmergencyAdvice() = runTest {
        val say = "记下了，11 月 23 日你说的症状：发高烧39度，寒战。"
        for (words in listOf("打卡：今天发高烧39度，还寒战", "打卡，今天发烧到39度，一直寒战")) {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("checkin", writes = setOf("checkin"), calls = calls) { _, _ ->
                """{"ok":true,"data":{"recorded":[41],"observed_at":"2026-11-23"},"say":"$say"}"""
            }
            var turn = 0
            val store = Store()
            agent(store, registry) { tools, _ ->
                if (turn++ == 0 && tools.any { it.name == "checkin" }) call("checkin", """{"symptoms":"发高烧39度，寒战"}""")
                else text("现在就去急诊，或者打 120，别在家吃药观察。我已经帮你记下了。")
            }.send(words)
            runCurrent()
            assertEquals(words, listOf("checkin"), calls.map { it.first })
            val answer = store.state.value.messages.last().text
            assertTrue("$words -> $answer", answer.startsWith("现在就去急诊") || answer.indexOf("120") in 0..40)
            assertTrue("$words -> $answer", say in answer)
            assertTrue("$words -> $answer", answer.indexOf("120") < answer.indexOf(say))
        }
    }

    @Test fun aRecordedCheckinIsToldInsteadOfTheNoRecordFallback() = runTest {
        val say = "记下了，11 月 23 日用了 2 片垫。"
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val registry = registry("checkin", writes = setOf("checkin"), calls = calls) { _, _ ->
            """{"ok":true,"data":{"recorded":[11],"observed_at":"2026-11-23"},"say":"$say"}"""
        }
        var turn = 0
        val store = Store()
        agent(store, registry) { tools, _ ->
            if (turn++ == 0 && tools.any { it.name == "checkin" }) call("checkin", """{"pads":2}""")
            else text("好的，已经帮你记好了今天的两片垫。")
        }.send("记录一下今天垫子用了俩")
        runCurrent()
        assertEquals(listOf("checkin"), calls.map { it.first })
        val answer = store.state.value.messages.last().text
        assertTrue(answer, say in answer)
        assertFalse(answer, "说不准办成没有" in answer)
    }
}
