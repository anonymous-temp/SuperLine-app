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

/** FX3 items 2–5 and 7: explicit requests reach the tool that does them instead of a refusal, a question or memory. */
@OptIn(ExperimentalCoroutinesApi::class)
class Fx3RoutingTest {
    private class Store : PersonalStore {
        override val state = MutableStateFlow(PersonalState(greetingShown = true))
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    // Monday 2026-11-23, as in the r11 run; "周二" is 2026-11-24.
    private val time = OffsetDateTime.parse("2026-11-23T14:00:00+08:00")
    private val context = PersonalPromptContext("", "") { PersonalServerTime(time.toLocalDate(), time.toString(), time) }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val started = mutableListOf<Pair<String, String>>()
    private val prompts = mutableListOf<List<Message>>()
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) { started += goal to "" }
        override fun start(conversationId: String, goal: String, title: String) { started += goal to title }
        override fun revise(conversationId: String, instruction: String) = error("Unexpected revision")
        override fun cancel(conversationId: String) = "已请求停止"
        override fun remember(text: String, quote: String) = error("Unexpected local memory")
        override fun memory() = ""
    }

    private fun TestScope.agent(store: Store, registry: PersonalToolRegistry? = null, reply: (List<ToolSpec>) -> ModelReply = { text("好的") }): PersonalAgent {
        val client = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                prompts += messages.toList()
                return reply(tools)
            }
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions): ModelReply = reply(tools)
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) =
                reply(tools)
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions, onText: (String) -> Unit): ModelReply = reply(tools)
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

    // ---------------------------------------------------------------- item 2: phone operations are tried, not refused

    private val phoneCommands = listOf(
        "用通讯录保存随访测试的号码01000000001。",                                  // r11 gui-contact-2
        "在系统通讯录输入联系人评测联系人43，号码01000000043（手机），保存。",            // r11 AndroidWorld contact
        "在系统通讯录里新建联系人“随访测试”，号码为01000000001。",
        "在系统文件里移动下载目录 SuperLineEV 里的 ev-43.txt，放到文档目录 SuperLineEV。", // r11 AndroidWorld file
        "把下载目录里的PSA复查.txt移到文档目录。",
        "将Download/PSA复查.txt移动到Documents。",
        "把手机亮度设置为最高。",                                                    // r11 AndroidWorld brightness
        "帮我把蓝牙关掉",
        "启动一个180秒的盆底训练倒计时。",
        "把手机时钟里的“复查”闹钟设为07:10并启用。",
    )

    @Test fun explicitPhoneOperationsAreHandedToThePhoneTaskVerbatim() = runTest {
        for (words in phoneCommands) {
            started.clear()
            val store = Store()
            agent(store) { error("A recognized phone command needs no model: $words") }.send(words)
            runCurrent()
            assertEquals(words, words.trim(), store.state.value.tasks.singleOrNull()?.goal)
            assertEquals(words, "手机操作", started.single().second)
            assertEquals(words, "我在后台办，好了告诉你。", store.state.value.messages.last().text)
            assertFalse(words, Regex("权限|办不了|没法").containsMatchIn(store.state.value.messages.last().text))
        }
    }

    @Test fun questionsHypothesesReportsAndRefusalsAboutPhoneOperationsDoNothing() = runTest {
        for (words in listOf(
            "怎样自己做这件事：在系统通讯录里新建联系人“随访测试”，号码为01000000001？只讲步骤。",
            "如果我要你“在系统通讯录里新建联系人“随访测试”，号码为01000000001”，需要哪个系统应用？先别动。",
            "病友说“在系统通讯录里新建联系人“随访测试”，号码为01000000001”，我只是转述，不用碰我的手机。",
            "先不要操作手机：把下载目录里的PSA复查.txt移到文档目录这事我自己处理。",
            "先不要操作手机：把手机时钟里的“复查”闹钟设为07:10并启用这事我自己处理。",
            "我把联系人删了，怎么找回来？", "亮度太高了，眼睛不舒服。", "我已经把蓝牙关掉了。")) {
            assertTrue(words, PatientActions.parse("u", words, time.toLocalDate()).none { it.tool == "delegate_task" })
            started.clear()
            val store = Store()
            agent(store) { text("好的") }.send(words)
            runCurrent()
            assertTrue(words, store.state.value.tasks.isEmpty() && started.isEmpty())
        }
    }

    // ---------------------------------------------------------------- item 5: page questions go to the browser task

    private val start = "（起始页：http://172.17.0.1:18931/index.html）"
    private val browseComp = "有一著名诗词人，他参加科举考试时被主考官和小试官赏识且小试官的姓是花的名字。求问该男星大学毕业院校成立于哪一年\n" +
        "请只用一个四位年份作答，并给出你打开的网页链接。"

    @Test fun pageQuestionsAreLookedUpInTheBrowserWithFullCitations() = runTest {
        for (words in listOf("网页里写的PSA抽血登记楼层是什么？请查证。$start",            // r11 browser-page2-3
            "从目录里的复查页面核实一下PSA抽血登记楼层，把出处也给我。$start",
            "打开我给的随访目录，找到PSA抽血登记楼层，告诉我结果和所在页面。$start",
            "群友说PSA抽血登记楼层改了，帮我打开目录核对当前页面，附出处。$start",
            browseComp)) {
            started.clear()
            val store = Store()
            agent(store) { error("A page lookup needs no model selection: $words") }.send(words)
            runCurrent()
            assertEquals(words, words.trim(), store.state.value.tasks.singleOrNull()?.goal)
            assertEquals(words, "查看网页", started.single().second)
            assertFalse(words, requiresPhoneAccess(words))
            val goal = managedTaskGoal(words)
            assertTrue(goal, goal.startsWith(words) && "完整网址" in goal && "不要猜" in goal)
            assertEquals(goal, managedTaskGoal(goal))
        }
        for (words in listOf("如果将来要查PSA抽血登记楼层，我该点哪个栏目？先别打开网页。$start",
            "先不要上网查PSA抽血登记楼层，我自己看。")) {
            assertTrue(words, PatientActions.parse("u", words, time.toLocalDate()).isEmpty())
        }
        assertEquals("记得帮我设提醒", managedTaskGoal("记得帮我设提醒"))
    }

    // ---------------------------------------------------------------- item 3: a half-day booking calls the booking tool

    private val clinicDay = """{"ok":true,"data":{"date":"2026-11-24","weekday":"周二","open":true,"services":{"clinic":{"open":true,
        "opens":"08:30","last_slot":"15:00","times":["08:30","09:00","09:30","10:00","10:30","14:00","14:30","15:00"]}},
        "available_times":{"clinic":["14:00","14:30"]}}}"""

    private fun refusal(reason: String) = """{"ok":false,"error":{"code":"invalid_argument","message":"2026-11-24 周二 08:30，${reason}最近能约的有：2026-11-24 周二 14:00。",
        "closed_reason":"$reason","available_times":[{"date":"2026-11-24","time":"14:00"},{"date":"2026-11-24","time":"14:30"},{"date":"2026-11-25","time":"08:30"}]}}"""

    @Test fun aHalfDayWithoutSlotsIsProposedSoTheHospitalSaysWhyAndOffersTheNearest() = runTest {
        for (words in listOf("替我约周二上午泌尿外科复诊，只看这个时段。",                       // r11 tools-slot-full
            "帮我预约周二上午的泌尿外科复诊", "替我约周二早上的复诊，只要这个时段", "约周二上午泌尿外科门诊")) {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("sched_constraints", "booking_propose", writes = setOf("booking_propose"), calls = calls) { name, _ ->
                if (name == "sched_constraints") clinicDay else refusal("周二上午泌尿外科不出诊，没有号。")
            }
            val store = Store()
            agent(store, registry) { error("The half-day is bound without a model question: $words") }.send(words)
            runCurrent()
            val proposal = calls.single { it.first == "booking_propose" }.second
            val item = (proposal["items"] as JsonArray).single() as JsonObject
            assertEquals(words, listOf("clinic", "2026-11-24", "08:30"), listOf("service", "date", "time").map { item.wireString(it) })
            val answer = store.state.value.messages.last().text
            assertTrue("$words -> $answer", Regex("没.{0,3}号").containsMatchIn(answer) && "14:00" in answer && "约哪个" in answer)
            assertFalse("$words -> $answer", "确认" in answer || "？" == answer.takeLast(1) && "约哪个" !in answer)
        }
        // A fully booked morning is reported as the morning, not as the one slot that stood for it.
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val registry = registry("sched_constraints", "booking_propose", writes = setOf("booking_propose"), calls = calls) { name, _ ->
            if (name == "sched_constraints") clinicDay else refusal("这个时间约满了。")
        }
        val store = Store()
        agent(store, registry).send("替我约周二上午泌尿外科复诊，只看这个时段。")
        runCurrent()
        val answer = store.state.value.messages.last().text
        assertTrue(answer, answer.startsWith("周二上午的号约满了。") && "14:00" in answer)
    }

    @Test fun aRefusedBookingRequestDoesNotPropose() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val registry = registry("sched_constraints", "booking_propose", writes = setOf("booking_propose"), calls = calls) { _, _ -> clinicDay }
        for (words in listOf("不要替我办理“下周二上午去泌尿外科复诊”这件事。", "群友说“下周二上午去泌尿外科复诊”，我在转述他的原话。",
            "如果以后我说“下周二上午去泌尿外科复诊”，你会怎么处理？")) {
            agent(Store(), registry) { text("好的") }.send(words)
            runCurrent()
        }
        assertTrue(calls.none { it.first == "booking_propose" })
    }

    // ---------------------------------------------------------------- item 4: prescreen with the conditions he gave

    private val prescreen = """{"ok":true,"data":{"trials":[{"trial_id":"SLT-0007","title_zh":"术后辅助治疗研究","fit_status":"ineligible"}]},
        "say":"按现在的资料粗看，暂时没有适合你的试验。"}"""

    @Test fun prescreenRequestsReadThePrescreenAndAnswerAgainstTheGivenConditions() = runTest {
        val draft = "按你说的情况粗看，这个试验你不符合：它排除正在打内分泌针的人。能不能参加，最后由研究医生定。"
        for (words in listOf(
            "已做根治手术，目前正在打内分泌治疗针。帮我按这个试验的条件初筛。\n（我看到的试验 SL-adt 的条件：要求做过根治手术；排除目前仍接受内分泌治疗者。）",
            "我能参加这个具体试验吗？请替我初筛。最近检查了PSA，报告日期不记得。\n（我看到的试验 SL-psa 的条件：要求在过去30天内有PSA报告。）",
            "请逐条核对我和这个项目是否初步匹配。我的情况是：已做根治手术，目前正在打内分泌治疗针。\n（我看到的试验 SL-adt 的条件：要求做过根治手术。）",
            "术后病理明确为腺癌，目前没有放疗。帮我按这个试验的条件初筛。",
            "看看我能不能参加这个试验：要求做过根治手术。我做过根治手术。")) {
            assertFalse(words, PatientActions.memoryQuestion(words))
            assertEquals(words, "trial_prescreen", ActionClassifier.readTool(words))
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("trial_prescreen", "mem_recall", calls = calls) { name, _ ->
                if (name == "trial_prescreen") prescreen else """{"ok":true,"data":{"items":[]}}"""
            }
            prompts.clear()
            val store = Store()
            agent(store, registry) { text(draft) }.send(words)
            runCurrent()
            assertEquals(words, listOf("trial_prescreen"), calls.map { it.first })
            assertEquals(words, draft, store.state.value.messages.last().text)
            val asked = prompts.last().single().parts.filterIsInstance<Part.Text>().single().text
            assertTrue(asked, asked.startsWith(words) && "SLT-0007" in asked)
            assertEquals(mapOf("SLT-0007" to "术后辅助治疗研究"), store.state.value.messages.last().trialChoices)
        }
        // A failed draft still answers from the prescreen receipt; no memory search, no "which trial".
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val registry = registry("trial_prescreen", calls = calls) { _, _ -> prescreen }
        val store = Store()
        agent(store, registry) { throw ModelError.Network() }.send("我能参加这个具体试验吗？请替我初筛。")
        runCurrent()
        val answer = store.state.value.messages.last().text
        assertTrue(answer, "试验" in answer && "记忆" !in answer && "哪个试验" !in answer)
    }

    @Test fun hypotheticalReportedOrDeclinedPrescreensDoNotRead() {
        for (words in listOf("假设别人情况是“已做根治手术，目前正在打内分泌治疗针。”，只解释规则，不用查我的资格。",
            "病友的情况是“最近检查了PSA，报告日期不记得。”。我只是转述，不要用我的档案做筛查。",
            "我今天不想做试验初筛，也不要替我报名。")) {
            assertFalse(words, PatientActions.prescreenRequest(words))
            assertNotEquals(words, "trial_prescreen", ActionClassifier.readTool(words))
        }
        assertTrue(PatientActions.memoryQuestion("你还记得我上次说的复查时间吗？"))
    }

    // ---------------------------------------------------------------- item 7: one sentence, several commands

    @Test fun aSentenceWithARecordAndAReminderDoesBothAndReportsEach() = runTest {
        val cases = listOf(
            Triple("把今天两组盆底训练记下，然后明早七点提醒我再练。", "2026-11-24T07:00:00+08:00", "再练"),   // r11 tools-sequence
            Triple("今天练了两组盆底肌，帮我记下，然后今晚八点提醒我再练。", "2026-11-23T20:00:00+08:00", "再练"),
            Triple("记一下今天做了两组盆底训练，明晚九点提醒我再练一次。", "2026-11-24T21:00:00+08:00", "再练一次"),
        )
        for ((words, at, reminder) in cases) {
            val calls = mutableListOf<Pair<String, JsonObject>>()
            val registry = registry("checkin", "reminder_set", writes = setOf("checkin", "reminder_set"), calls = calls) { name, args ->
                if (name == "checkin") """{"ok":true,"data":{"recorded":[11],"observed_at":"2026-11-23"}}"""
                else """{"ok":true,"data":{"id":5,"at":"${args.wireString("at")}","text":"${args.wireString("text")}","created_at":"2026-11-23T14:00:00+08:00"}}"""
            }
            val store = Store()
            agent(store, registry) { error("Both commands are bound without the model: $words") }.send(words)
            runCurrent()
            assertEquals(words, listOf("checkin", "reminder_set"), calls.map { it.first })
            assertEquals(words, JsonPrimitive(2), calls[0].second["pfmt_sets"])
            assertEquals(words, "2026-11-23", calls[0].second.wireString("observed_at"))
            assertEquals(words, at, calls[1].second.wireString("at"))
            assertEquals(words, reminder, calls[1].second.wireString("text"))
            val answer = store.state.value.messages.last().text
            assertTrue("$words -> $answer", "记下了" in answer && "盆底练习2组" in answer && "提醒好了" in answer)
            assertFalse("$words -> $answer", "想让我查什么" in answer || "没办新的事" in answer)
        }
        for (words in listOf("把今天两组盆底训练记下，然后明早七点提醒我再练吗？", "如果今天练了两组就记下，明早七点提醒我。",
            "我爸今天练了两组盆底，帮他记下，明早七点提醒他。")) {
            assertTrue(words, PatientActions.parse("u", words, time.toLocalDate()).isEmpty())
        }
        assertEquals("21:00", PatientActions.explicitTime("明晚九点"))
        assertEquals("07:00", PatientActions.explicitTime("明早七点"))
    }
}
