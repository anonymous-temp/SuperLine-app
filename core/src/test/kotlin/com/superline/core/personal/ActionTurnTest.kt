package com.superline.core.personal

import com.superline.core.mcp.ConfirmGrant
import com.superline.core.mcp.ConfirmOperation
import com.superline.core.mcp.ConfirmRun
import com.superline.core.mcp.GuardedMcpEndpoint
import com.superline.core.mcp.withManagedInvocation
import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.cap.mcp.McpEndpoint
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.cap.mcp.McpToolDescriptor
import com.wangzan101.mika.core.cap.mcp.McpAnnotations
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import com.wangzan101.mika.core.shell.A11yObservation
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ActionTurnTest {
    private class Store : PersonalStore {
        override val state = MutableStateFlow(PersonalState(greetingShown = true))
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private val time = OffsetDateTime.parse("2026-11-21T14:00:00+08:00")
    private val context = PersonalPromptContext("", "") { PersonalServerTime(time.toLocalDate(), time.toString(), time) }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("one", name, args)), StopReason.ToolUse, null)
    private val options = mutableListOf<ChatRequestOptions>()
    private val selectionPrompts = mutableListOf<String>()
    private val selectionHistory = mutableListOf<List<Message>>()
    private val classifications = mutableListOf<JsonObject>()
    private val timing = mutableListOf<String>()
    private val started = mutableListOf<String>()
    private val cancellations = mutableListOf<String>()
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) { started += goal }
        override fun revise(conversationId: String, instruction: String) = error("Unexpected revision")
        override fun cancel(conversationId: String): String {
            cancellations += conversationId
            return "已请求停止"
        }
        override fun remember(text: String, quote: String) = error("Unexpected local memory")
        override fun memory() = ""
    }
    private fun TestScope.agent(
        store: Store, registry: PersonalToolRegistry? = null, memory: PersonalMemory? = null,
        phoneAccessibility: MutableStateFlow<A11yObservation>? = null,
        cardTrial: suspend (String) -> Pair<String, String>? = { null },
        reply: suspend (List<ToolSpec>, (String) -> Unit) -> ModelReply = { _, _ -> error("Unexpected generation") },
    ): PersonalAgent {
        val client = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
                error("Expected streaming")
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions): ModelReply {
                assertEquals(ChatRequestOptions(thinking = false, jsonObject = true), options)
                assertTrue(tools.isEmpty() && "JSON" in system)
                classifications += parseObject((messages.single().parts.single() as Part.Text).text)!!
                return reply(tools) {}
            }
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) =
                reply(tools, onText)
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions, onText: (String) -> Unit): ModelReply {
                this@ActionTurnTest.options += options
                selectionPrompts += system
                selectionHistory += messages.toList()
                return reply(tools, onText)
            }
        }
        return PersonalAgent(store, backgroundScope, { client }, actions, promptContext = context,
            phoneAccessibility = { phoneAccessibility }, toolRegistry = registry, serverMemory = memory, cardTrial = cardTrial, actionOwner = { "subject" }, logTiming = timing::add)
    }

    @Test fun r5DailyReportsDispatchAllFieldsAndUseAtomicWriteReceipt() = runTest {
        val cases = mapOf(
            "今天用了两片垫，夜里起了两次" to """{"pads":2,"nocturia":2}""",
            "帮我记一下今天的打卡：夜尿三次，尿垫两片" to """{"pads":2,"nocturia":3}""",
            "盆底肌练了三组，请记入今天的打卡" to """{"pfmt_sets":3}""",
            "今日起夜一次，换了三片尿垫" to """{"nocturia":1,"pads":3}""",
            "今天用垫两片，夜里上了两趟厕所" to """{"pads":2,"nocturia":2}""",
            "今天小便有点疼" to """{"symptoms":"小便有点疼"}""",
        )
        for ((words, json) in cases) {
            val store = Store()
            val expected = parseObject(json)!!
            val sent = mutableListOf<JsonObject>()
            val descriptor = McpToolDescriptor("checkin", "", buildJsonObject {
                put("type", "object")
                put("properties", JsonObject((expected.keys + "observed_at").associateWith { buildJsonObject {} }))
            }, McpAnnotations(readOnlyHint = false))
            val registry = PersonalToolRegistry {
                PersonalToolRegistry.snapshot("superline", listOf(descriptor), emptySet(), null, true) { _, _, args ->
                    sent += args
                    McpResult("""{"ok":true,"data":{"recorded":${expected.keys.indices.map { it + 1 }},"observed_at":"2026-11-21"}}""")
                }
            }
            agent(store, registry) { _, _ -> text("好的") }.send(words)
            runCurrent()
            assertEquals(words, 1, sent.size)
            val args = sent.single()
            assertEquals(words, args.wireString("source_text"))
            assertEquals(expected, JsonObject(args - "observed_at" - "request_id" - "reason" - "source_text"))
            assertEquals("2026-11-21", args.wireString("observed_at"))
            assertTrue(store.state.value.messages.last().text.contains("记下了"))
        }
        assertNotNull(PatientActions.parse("u", "请记入今天的打卡", time.toLocalDate()).single().clarification)
    }

    @Test fun r5CheckinConflictAndReadOnlyQuestionsUseStoredValues() = runTest {
        val calls = mutableListOf<String>()
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf("checkin", "ledger_query").map { ToolSpec(it, "", "{}") }, setOf("checkin")) { c, _ ->
                calls += c.name
                if (c.name == "checkin") McpResult("""{"ok":true,"data":{"status":"already_recorded","observed_at":"2026-11-21","existing_items":[{"id":12,"point":"x_pads","value":4}]}}""")
                else {
                    assertEquals("2026-11-21", parseObject(c.argsJson)?.wireString("since"))
                    McpResult("""{"ok":true,"data":{"facts":[{"id":12,"point":"x_pads","value":4,"observed_at":"2026-11-21"}]}}""")
                }
            }
        }
        val store = Store()
        val agent = agent(store, registry)
        for (words in listOf("今天用了两片垫，夜里起了两次", "我今天记过了吗", "今天打过卡没有？",
            "查查我今天有没有打卡", "今天用垫记了几片？", "查一下今天的打卡记录")) {
            agent.send(words)
            runCurrent()
            val answer = store.state.value.messages.last().text
            assertTrue(answer, "用垫4片" in answer && "起夜2次" !in answer)
        }
        assertEquals(listOf("checkin") + List(5) { "ledger_query" }, calls)
        assertEquals(1, store.state.value.operations.size)
    }

    @Test fun r5QuestionsConditionalsAndReportedSpeechCannotWrite() {
        for (words in listOf("我今天记过了吗", "今天用了两片垫吗", "要是今天用了两片垫", "我爸今天用了两片垫",
            "护士说今天夜尿两次", "今天打算练三组盆底肌", "今天做了三组", "今天用了两片垫，先别记")) {
            assertTrue(words, PatientActions.parse("u", words, time.toLocalDate()).isEmpty())
        }
        assertEquals("ledger_query", ActionClassifier.readTool("我今天记过了吗"))
    }

    @Test fun r5DelegatesExplicitPhoneGoalsVerbatim() = runTest {
        assertEquals("餐厅约好了。", ActionReplyPolicy.stockCardText("餐厅约好了。", false))
        for (goal in listOf("帮我打开手机的时钟 App，定个 12 月 1 日早上 6 点 50 的闹钟，提醒我去抽血",
            "在手机上设个闹钟提醒我复诊", "用手机时钟定个七点的闹钟，标签写打针", "打开时钟应用，设提醒去抽血")) {
            val store = Store()
            agent(store) { _, _ -> text("好的") }.send(goal)
            runCurrent()
            assertEquals(goal, goal, store.state.value.tasks.singleOrNull()?.goal)
            assertFalse(ActionReplyPolicy.medicalCardRequest(goal))
            assertEquals("闹钟已设置，提醒您抽血。", ActionReplyPolicy.stockCardText("闹钟已设置，提醒您抽血。",
                ActionReplyPolicy.medicalCardRequest(goal)))
        }
    }

    @Test fun r5DelegatesBrowserWithoutWaitingForPhoneAccess() = runTest {
        val url = "https://85.189.66.192/hospital/clinic?dept=urology"
        for (goal in listOf("帮我打开 $url 看看泌尿外科这周的专家门诊", "访问 $url 查一下门诊安排",
            "用浏览器看看 $url 的专家出诊时间", "上网查查泌尿外科这周哪些专家坐诊",
            "到 $url 上查查这周的门诊", "帮我在 $url 看看今天谁出诊", "查一下这个链接 $url 上的排班")) {
            val store = Store()
            agent(store, phoneAccessibility = MutableStateFlow(A11yObservation(true, false))) { _, _ -> text("好的") }.send(goal)
            runCurrent()
            assertEquals(goal, goal, store.state.value.tasks.singleOrNull()?.goal)
            assertFalse(requiresPhoneAccess(goal))
        }
    }

    @Test fun r5BookingBuildsOneProposalFromDatedServiceAvailability() = runTest {
        for (words in listOf("帮我约下周二上午的抽血和打针", "请预约下周二早上采血和注射",
            "下周二上午抽血、打针，请出方案", "给我约下周二最早的验血和注射")) {
            val calls = mutableListOf<Part.ToolCall>()
            val registry = PersonalToolRegistry {
                ReadToolTurn(listOf("sched_constraints", "booking_propose").map { ToolSpec(it, "", "{}") }, setOf("booking_propose")) { c, _ ->
                    calls += c
                    if (c.name == "sched_constraints") McpResult("""{"ok":true,"data":{"date":"2026-11-24","available_times":{"lab":["09:30","07:45"],"inject":["14:30","08:15"]}}}""")
                    else McpResult("""{"ok":true,"card":"card_0123456789ab","data":{"status":"awaiting_confirmation","proposal_id":"prop_0123456789ab"}}""")
                }
            }
            val store = Store()
            agent(store, registry) { _, _ -> text("好的") }.send(words)
            runCurrent()
            assertEquals(words, listOf("sched_constraints", "booking_propose"), calls.map { it.name })
            assertEquals(listOf("card_0123456789ab"), store.state.value.messages.last().cardIds)
            val items = parseObject(calls.last().argsJson)!!["items"]!!.jsonArray.map { it.jsonObject }
            assertEquals(mapOf("lab" to "07:45","inject" to "08:15"), items.associate { it.wireString("service") to it.wireString("time") })
            assertTrue(items.all { it.wireString("date") == "2026-11-24" })
        }
        val prior = ActionIntent("p", 0, "booking_propose", words = "约下周二抽血")
        for (reply in listOf("就约早上第一个号", "最早的号", "早上第一个", "选最早的时段")) {
            assertNotNull(reply, PatientActions.clarificationAnswer("u", reply, prior))
        }
    }

    @Test fun r5EarliestSelectionUsesFreshSlotsAndOneConfirmation() = runTest {
        for (choice in listOf("就约早上第一个号", "最早的号", "早上第一个", "选最早的时段")) {
            val store = Store()
            val sent = mutableListOf<Part.ToolCall>()
            val registry = PersonalToolRegistry {
                val names = listOf("booking_propose", "booking_submit", "sched_constraints")
                ReadToolTurn(names.map { ToolSpec(it, "", "{}") }, names.take(2).toSet()) { c, _ ->
                    sent += c
                    when (c.name) {
                        "sched_constraints" -> McpResult("""{"ok":true,"data":{"date":"2026-11-24","available_times":{"lab":["09:00","08:15"]}}}""")
                        "booking_propose" -> McpResult("""{"ok":true,"card":"card_0123456789ab","data":{"proposal_id":"prop_0123456789ab"}}""")
                        else -> McpResult("""{"ok":true,"data":{"status":"declined","proposal_id":"prop_0123456789ab"}}""")
                    }
                }
            }
            val agent = agent(store, registry) { _, _ -> text("您想约几点？") }
            agent.send("帮我约下周二抽血")
            runCurrent()
            assertTrue(sent.isEmpty())
            agent.send(choice)
            runCurrent()
            assertEquals(choice, listOf("sched_constraints", "booking_propose", "booking_submit"), sent.map { it.name })
            assertEquals("08:15", parseObject(sent[1].argsJson)!!["items"]!!.jsonArray.single().jsonObject.wireString("time"))
            assertEquals(listOf("card_0123456789ab"), store.state.value.messages.last().cardIds)
        }
        val day = time.toLocalDate()
        for (body in listOf("""{"date":"2026-11-20","available_times":{"lab":["07:00"]}}""",
            """{"date":"2026-11-21","available_times":{"lab":["14:00"]}}""",
            """{"date":"2026-11-21","services":{"lab":{"opens":"07:00"}}}""",
            """{"date":"2026-11-21","truncated":true,"available_times":{"lab":["07:00"]}}""")) {
            assertNull(ScheduleBinding.availableProposal(parseObject(body)!!, day, setOf("lab"), "上午最早的号"))
        }
    }

    @Test fun sd01Sd02Sd03Sd16BindMinutesSourceAndIndividualReceipts() = runTest {
        val store = Store()
        val schema = Json.parseToJsonElement("""{"type":"object","properties":{"text":{},"in_minutes":{}}}""").jsonObject
        val descriptor = McpToolDescriptor("reminder_set", "设提醒", schema, McpAnnotations(readOnlyHint = false))
        val sent = mutableListOf<JsonObject>()
        val registry = PersonalToolRegistry {
            PersonalToolRegistry.snapshot("superline", listOf(descriptor), emptySet(), null, true) { _, _, args ->
                val op = store.state.value.operations.last()
                assertEquals(args.wireString("request_id"), op.requestId)
                assertEquals("dispatching", op.receipt.stage)
                sent += args
                val target = args.wireString("text")
                if (target == "走走") McpResult("""{"ok":false,"error":{"code":"invalid_argument"}}""", true)
                else {
                    val at = time.plusMinutes(args.getValue("in_minutes").jsonPrimitive.long)
                    McpResult("""{"ok":true,"data":{"id":${sent.size},"at":"$at","text":"$target"}}""")
                }
            }
        }
        val agent = agent(store, registry)
        agent.send("一分钟后提醒我起来活动"); runCurrent()
        assertTrue(store.state.value.messages.last().text.contains("14:01 提醒你起来活动"))
        agent.send("两分钟后提醒喝水，一分钟后提醒走走"); runCurrent()
        val partial = store.state.value.messages.last().text
        assertTrue(partial.contains("14:02 提醒你喝水"))
        assertTrue(partial.contains("没设上「走走」"))
        assertEquals(listOf(1, 2, 1), sent.map { it.getValue("in_minutes").jsonPrimitive.int })
        assertEquals(3, sent.map { it["request_id"] }.distinct().size)
        assertEquals(2, store.state.value.operations.map { it.source }.distinct().size)
        agent.send("一分钟后提醒我"); runCurrent()
        assertTrue(store.state.value.messages.last().text.contains("提醒你什么事"))
        assertEquals(3, sent.size)
        assertEquals(60, PatientActions.parse("u", "一小时后提醒我喝水", null).single().args["in_minutes"]?.jsonPrimitive?.int)
        assertFalse(PatientActions.parse("u", "一分钟后提醒我喝水", null).single().accepts(
            Part.ToolCall("fake", "reminder_set", """{"in_minutes":16,"text":"喝水"}""")))
    }

    @Test fun sd04Sd05SavingIsPrivateUntilReceiptAndChatStreamsWithoutReplay() = runTest {
        val store = Store()
        val release = CompletableDeferred<Unit>()
        val chat = CompletableDeferred<Unit>()
        var saves = 0
        val memory = object : PersonalMemory {
            override suspend fun open() = ""
            override suspend fun recall(query: String) = ""
            override suspend fun remember(text: String, users: List<PersonalMessage>) = error("Expected typed write")
            override suspend fun write(text: String, users: List<PersonalMessage>, requestId: String?): MemoryWrite {
                saves++
                assertEquals(store.state.value.operations.single().requestId, requestId)
                release.await()
                return MemoryWrite(MemoryStage.Saving, "正在保存。")
            }
        }
        val agent = agent(store, memory = memory) { tools, preview ->
            if (tools.any { it.name == "remember" }) {
                preview("我记下了")
                call("remember", """{"text":"我喜欢听京剧"}""")
            } else {
                preview("花脸"); chat.await(); text("花脸很有特色。")
            }
        }
        agent.send("记住，我喜欢听京剧"); runCurrent()
        assertEquals("正在办…", agent.preview.value)
        assertTrue(store.state.value.messages.none { it.role == "assistant" })
        release.complete(Unit); runCurrent()
        assertEquals("正在记：我喜欢听京剧。", store.state.value.messages.last().text)
        agent.send("聊聊花脸"); runCurrent()
        assertEquals("花脸", agent.preview.value)
        chat.complete(Unit); runCurrent()
        assertEquals("花脸很有特色。", store.state.value.messages.last().text)
        assertEquals(1, saves)
        assertEquals(listOf(ChatRequestOptions("remember", false)), options)
    }

    @Test fun sd11Sd12Sd14RepairOneSelectionAndKeepPhoneRestrictions() = runTest {
        val words = "打开美团看看附近药店，只看不下单"
        for (works in listOf(false, true)) {
            val store = Store()
            var requests = 0
            val agent = agent(store) { tools, preview ->
                if (tools.none { it.name == "delegate_task" }) return@agent call("delegate_task", """{"title":"打开","goal":"$words"}""")
                requests++
                preview("这就打开")
                if (works && requests == 2) call("delegate_task", """{"title":"查药店","goal":"$words"}""")
                else text("好的")
            }
            agent.send(words); runCurrent()
            assertEquals(2, requests)
            assertEquals(if (works) 1 else 0, store.state.value.tasks.size)
            val answer = store.state.value.messages.last().text
            if (works) {
                assertEquals(words, started.single())
                assertEquals(store.state.value.tasks.single().id, store.state.value.operations.single().taskId)
                assertTrue(answer.startsWith("我在后台办"))
            } else assertTrue(answer.contains("没能让手机去办"))
            agent.send("不要打开美团，我只是问怎么查药店"); runCurrent()
            assertEquals(if (works) 1 else 0, store.state.value.tasks.size)
            assertEquals(2, requests)
        }
        for (wordsWithoutConsent in listOf("如果一分钟后提醒我喝水", "我说的是‘提醒我’，现在别设", "先别办，帮我约抽血")) {
            assertTrue(PatientActions.parse("x", wordsWithoutConsent, null).isEmpty())
        }
    }

    @Test fun t12PhoneHandoffWaitsForReconnectOrTimesOutWithoutStarting() = runTest {
        val words = "帮我打开美团看看附近药店，只看不下单"
        for (reconnect in listOf(false, true)) {
            val service = MutableStateFlow(A11yObservation(enabled = true, connected = false))
            val store = Store()
            val agent = agent(store, phoneAccessibility = service) { _, _ ->
                call("delegate_task", """{"title":"查看附近药店","goal":"$words"}""")
            }
            agent.send(words)
            runCurrent()
            advanceTimeBy(4_999)
            runCurrent()
            assertTrue(store.state.value.messages.none { it.role == "assistant" })
            assertTrue(started.isEmpty() && options.isEmpty() && store.state.value.tasks.isEmpty())
            if (reconnect) {
                service.value = A11yObservation(enabled = true, connected = true)
                runCurrent()
                assertEquals(listOf(words), started)
                assertEquals("handed_off", store.state.value.operations.single().receipt.stage)
                assertEquals("我在后台办，好了告诉你。", store.state.value.messages.last().text)
            } else {
                advanceTimeBy(1)
                runCurrent()
                assertEquals("手机正在重新连上，过一会儿再说一次。", store.state.value.messages.last().text)
                service.value = A11yObservation(enabled = true, connected = true)
                runCurrent()
                assertTrue(started.isEmpty() && options.isEmpty())
                assertTrue(store.state.value.tasks.isEmpty() && store.state.value.operations.isEmpty())
            }
        }
    }

    @Test fun compoundRequestsShareOneRepairAndKeepDistinctTargets() = runTest {
        val store = Store()
        val agent = agent(store) { _, _ -> text("好的") }
        agent.send("打开美团看看附近药店，然后记住我喜欢京剧"); runCurrent()
        assertEquals(listOf("delegate_task", "delegate_task", "remember"), options.map { it.function })
        assertTrue(store.state.value.operations.isEmpty())
        val answer = store.state.value.messages.last().text
        assertTrue(answer.contains("没能让手机去办") && answer.contains("这次没记上"))
        val native = PatientActions.parse("u", "帮我查几个开源个人助手项目", null).single()
        assertEquals("delegate_task", native.tool)
        assertEquals("帮我查几个开源个人助手项目", native.args.wireString("goal"))
    }

    @Test fun sd09Sd10ReadActualTrialRunsBeforeRetryOrProgress() = runTest {
        val trial = "SLT-0007"
        fun run(id: String, status: String) = """{"trial_id":"$id","job_id":"job-$id","status":"$status"}"""
        var records = run(trial, "failed")
        val calls = mutableListOf<String>()
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf("trial_match_start", "trial_match_result").map { ToolSpec(it, "", "{}") }, setOf("trial_match_start")) { c, _ ->
                calls += c.name
                if (c.name == "trial_match_result") McpResult("""{"ok":true,"data":{"runs":[$records]}}""")
                else McpResult("""{"ok":true,"data":${run(trial, "queued")}}""")
            }
        }
        val store = Store()
        val agent = agent(store, registry) { specs, _ ->
            assertTrue(specs.single().name in setOf("trial_match_start", "trial_match_result"))
            call(specs.single().name, """{"trial_id":"$trial"}""")
        }
        agent.send("再试一次"); runCurrent()
        assertEquals(listOf("trial_match_result", "trial_match_start"), calls)
        assertTrue(store.state.value.messages.last().text.contains("排上队"))
        records = run(trial, "running")
        agent.send("核对到哪了？"); runCurrent()
        assertTrue(store.state.value.messages.last().text.contains("正在核对"))
        records = run(trial, "failed") + "," + run("SLT-0008", "failed")
        agent.send("再试一次"); runCurrent()
        assertTrue(store.state.value.messages.last().text.contains("登记号"))
        assertEquals(1, calls.count { it == "trial_match_start" })
    }

    @Test fun sd19SplitClaimNeverBecomesReadableOrEntersHistory() = runTest {
        val store = Store()
        val release = CompletableDeferred<Unit>()
        val agent = agent(store) { _, preview ->
            preview("提醒已经"); preview("提醒已经设好了"); release.await()
            text("提醒已经设好了")
        }
        agent.send("聊聊京剧"); runCurrent()
        assertEquals("正在办…", agent.preview.value)
        assertTrue(store.state.value.messages.none { it.role == "assistant" })
        release.complete(Unit); runCurrent()
        assertTrue(store.state.value.messages.last().text.contains("说不准办成没有"))
        assertTrue(store.state.value.operations.isEmpty())
        val plain = "我会在这里听您说。"
        assertEquals(plain, ActionReplyPolicy.Publication().preview(plain))
        assertEquals(plain, ActionReplyPolicy.Publication().finish(plain))
    }

    @Test fun unknownDispatchSurvivesRestartWithoutASecondWrite() = runTest {
        val store = Store()
        val words = "一分钟后提醒我喝水"
        store.state.value = PersonalState(messages = listOf(PersonalMessage("old", "user", words, 1, handled = false)),
            greetingShown = true, operations = listOf(PersonalOperation(
                "subject", "old", 0, "reminder_set", "fingerprint", "original-request", "native-call"
            )))
        agent(store)
        runCurrent()
        assertEquals(1, store.state.value.operations.size)
        assertTrue(store.state.value.messages.last().text.contains("说不准"))
        assertTrue(store.state.value.messages.all { it.handled })
    }

    @Test fun readOnlyInboxCannotPublishOrRepairAnActionClaim() = runTest {
        val store = Store()
        val release = CompletableDeferred<Unit>()
        val agent = agent(store) { tools, preview ->
            assertTrue(tools.none { it.name == "remember" })
            preview("记住了"); release.await(); text("我记住了。")
        }
        agent.receiveInbox("subject", com.superline.core.inbox.InboxMessage(7, 1, "lab_result", "有新消息。", "聊几句", null))
        runCurrent()
        assertEquals("正在办…", agent.preview.value)
        release.complete(Unit); runCurrent()
        assertTrue(store.state.value.messages.last().text.contains("说不准办成没有"))
        assertTrue(store.state.value.operations.isEmpty())
        assertTrue(store.state.value.turnOutbox.isEmpty())
    }

    private val proposalArgs = """{"items":[{"service":"lab","date":"2026-11-23","time":"08:00"}]}"""
    private val proposalId = "prop_0123456789ab"

    @Test fun t7BookingPhrasesSelectProposalAndUseNativeSubmissionReceipt() = runTest {
        val writes = mutableListOf<String>()
        val registry = PersonalToolRegistry {
            val specs = listOf("booking_propose", "booking_submit").map { ToolSpec(it, "", "{}") }
            ReadToolTurn(specs, specs.map { it.name }.toSet()) { c, _ ->
                writes += c.name
                if (c.name == "booking_propose") {
                    assertEquals("lab", parseObject(c.argsJson)!!["items"]!!.jsonArray.single().jsonObject.wireString("service"))
                    McpResult("""{"ok":true,"data":{"proposal_id":"$proposalId"},"card":"card_0123456789ab"}""")
                } else {
                    assertEquals(proposalId, parseObject(c.argsJson)?.wireString("proposal_id"))
                    McpResult("""{"ok":true,"data":{"status":"submitted","proposal_id":"$proposalId","booking_ids":["b1"]}}""")
                }
            }
        }
        // T7 quotes the first and last requests verbatim; the middle three exercise the reported variants.
        val phrases = listOf("帮我约下周一早上 8 点抽血", "帮我约下星期一上午八点抽血",
            "帮我约抽血，下周一 08:00", "帮我约一下下周一早八点的采血", "下周一 7:30 抽血，出方案")
        for (words in phrases) {
            val store = Store()
            val agent = agent(store, registry) { specs, _ ->
                assertEquals("booking_propose", specs.single().name)
                val args = if ("7:30" in words) proposalArgs.replace("08:00", "07:30") else proposalArgs
                call("booking_propose", args.dropLast(1) + ""","reason":"按患者指定时间"}""")
            }
            agent.send(words); runCurrent()
            assertEquals("已经约好了。", store.state.value.messages.last().text)
            assertEquals(listOf("card_0123456789ab"), store.state.value.messages.last().cardIds)
        }
        assertTrue(selectionPrompts.all { time.toString() in it })
        assertEquals(phrases.flatMap { listOf("booking_propose", "booking_submit") }, writes)
        assertEquals(phrases.map { ChatRequestOptions("booking_propose", false) }, options)
    }

    @Test fun t7MissingTimeGetsOneModelQuestionAndNoProposal() = runTest {
        var dispatched = 0
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("booking_propose", "", "{}")), setOf("booking_propose")) { _, _ ->
                dispatched++
                McpResult("""{"ok":false,"error":{"code":"slot_unavailable"}}""", true)
            }
        }
        val store = Store()
        val agent = agent(store, registry) { specs, _ ->
            if ("clarification" in specs.single().parametersJsonSchema)
                call("booking_propose", """{"clarification":"您方便什么时候来抽血？"}""")
            else call("booking_propose", proposalArgs)
        }
        agent.send("帮我约抽血"); runCurrent()
        assertEquals("您方便什么时候来抽血？", store.state.value.messages.last().text)
        assertEquals(listOf(ChatRequestOptions("booking_propose", false)), options)
        assertEquals(0, dispatched)
        assertTrue(store.state.value.operations.isEmpty())
        agent.send("下周一早上 8 点"); runCurrent()
        assertEquals(1, dispatched)
        assertEquals("这次没约成。", store.state.value.messages.last().text)
    }

    @Test fun t7TrialRecommendationAndRetryReachOneNamedStartEach() = runTest {
        val trial = "NCT04972669"
        val title = "高危前列腺癌术后患者的随机 II/III 期试验"
        val starts = mutableListOf<String>()
        val registry = PersonalToolRegistry {
            val specs = listOf("trial_prescreen", "trial_match_result", "trial_match_start").map { ToolSpec(it, "", "{}") }
            ReadToolTurn(specs, setOf("trial_match_start")) { c, _ -> when (c.name) {
                "trial_prescreen" -> McpResult("""{"ok":true,"data":{"trials":[{"trial_id":"$trial","title_zh":"$title"}]}}""")
                "trial_match_result" -> McpResult("""{"ok":true,"data":{"runs":[]}}""")
                else -> {
                    starts += c.argsJson
                    McpResult("""{"ok":true,"data":{"status":"awaiting_confirmation","trial_id":"$trial"},"card":"card_0123456789ab"}""")
                }
            } }
        }
        val store = Store()
        val agent = agent(store, registry) { specs, _ ->
            if (specs.any { it.name == "trial_prescreen" }) text("有一项$title，要不要逐条核对？")
            else {
                assertEquals("trial_match_start", specs.single().name)
                call("trial_match_start", """{"trial_id":"$trial"}""")
            }
        }
        agent.send("有没有适合我的临床试验"); runCurrent()
        for (words in listOf("好，请逐条核对这一项", "再试一次，请核对…", "核对一下那个前列腺癌术后的试验")) {
            agent.send(words); runCurrent()
            assertEquals("这个试验的核对还等你点同意。", store.state.value.messages.last().text)
        }
        assertTrue(selectionPrompts.all { trial in it })
        assertTrue(selectionHistory.first().flatMap { it.parts }.filterIsInstance<Part.Text>().any { title in it.text })
        assertEquals(List(3) { ChatRequestOptions("trial_match_start", false) }, options)
        assertEquals(List(3) { """{"trial_id":"$trial"}""" }, starts)
    }

    @Test fun t7AmbiguousRecommendationCannotStartEvenIfModelGuesses() = runTest {
        val store = Store()
        store.state.value = store.state.value.copy(messages = listOf(PersonalMessage("prior", "assistant",
            "有两个试验，SLT-0007 和 SLT-0008。", 1)))
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("trial_match_start", "", "{}")), setOf("trial_match_start")) { _, _ ->
                error("Ambiguous reference must not reach dispatch")
            }
        }
        val agent = agent(store, registry) { specs, _ ->
            assertTrue("clarification" in specs.single().parametersJsonSchema)
            if (options.size == 1) call("trial_match_start", """{"trial_id":"SLT-0007"}""")
            else call("trial_match_start", """{"clarification":"您想核对刚才提到的哪一项试验？"}""")
        }
        agent.send("好，请逐条核对这一项"); runCurrent()
        assertEquals("您想核对刚才提到的哪一项试验？", store.state.value.messages.last().text)
        assertEquals(2, options.size)
        assertTrue(store.state.value.operations.isEmpty())
    }

    @Test fun t8RepeatCompletedTrialStartsAgainAndReportsTheNewReceiptOnly() = runTest {
        val id = "NCT06723665"
        val done = """{"trial_id":"$id","job_id":"old","status":"done","verdict":"eligible"}"""
        var starts = 0
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf("trial_match_start", "trial_match_result").map { ToolSpec(it, "", "{}") },
                setOf("trial_match_start")) { c, _ ->
                if (c.name == "trial_match_result") McpResult("""{"ok":true,"data":{"runs":[$done]}}""")
                else {
                    assertEquals(id, parseObject(c.argsJson)?.wireString("trial_id"))
                    starts++
                    if (starts == 1) McpResult("""{"ok":true,"data":{"trial_id":"$id","status":"awaiting_confirmation"},"card":"card_0123456789ab"}""")
                    else McpResult("""{"ok":true,"data":${done.dropLast(1)},"historical":true,"already":true}}""")
                }
            }
        }
        val store = Store()
        val agent = agent(store, registry) { specs, _ -> call(specs.single().name, """{"trial_id":"$id"}""") }
        val words = listOf("再核对一次这个试验，我同意", "再试一次", "重新核对", "再核一次", "重跑", "再查一遍")
        for ((index, request) in words.withIndex()) {
            agent.send(request); runCurrent()
            val answer = store.state.value.messages.last()
            if (index == 0) {
                assertEquals(listOf("card_0123456789ab"), answer.cardIds)
                assertTrue("确认卡" in answer.text)
            } else {
                assertTrue("核对过了" in answer.text && "符合" in answer.text && "再确认" !in answer.text)
                assertTrue(answer.cardIds.isEmpty())
            }
        }
        assertEquals(words.size, starts)
        assertEquals(words.map { ChatRequestOptions("trial_match_start", false) }, options)
    }

    @Test fun t8TrialOrdinalAndNameResolveAgainstDisplayedRecommendation() = runTest {
        val first = "NCT06723665"
        val second = "NCT07658573"
        val psma = "PSMA PET/CT 显像研究"
        for ((request, expected) in listOf("核对第一项，PSMA PET/CT 显像研究" to first, "PSMA 那项" to first,
            "第二项" to second, "上面那个" to first, "核对第二项，PSMA PET/CT 显像研究" to null)) {
            val starts = mutableListOf<String>()
            val registry = PersonalToolRegistry {
                ReadToolTurn(listOf("trial_match_result", "trial_match_start").map { ToolSpec(it, "", "{}") },
                    setOf("trial_match_start")) { c, _ ->
                    if (c.name == "trial_match_result") McpResult("""{"ok":true,"data":{"runs":[]}}""")
                    else {
                        starts += parseObject(c.argsJson)!!.getValue("trial_id").jsonPrimitive.content
                        McpResult("""{"ok":true,"data":{"trial_id":"$expected","status":"awaiting_confirmation"},"card":"card_0123456789ab"}""")
                    }
                }
            }
            val store = Store()
            // The model showed the two verified rows in a different order from the tool.
            store.update { it.copy(messages = listOf(PersonalMessage("prior", "assistant",
                "1. $first（$psma） 2. $second（AI 回顾性研究）", 0,
                trialChoices = linkedMapOf(second to "AI 回顾性研究", first to psma)))) }
            val agent = agent(store, registry) { specs, _ ->
                if ("clarification" in specs.single().parametersJsonSchema)
                    call("trial_match_start", """{"clarification":"您想核对哪一项？"}""")
                else call("trial_match_start", """{"trial_id":"$expected"}""")
            }
            agent.send("好，请逐条核对这一项"); runCurrent()
            assertEquals("您想核对哪一项？", store.state.value.messages.last().text)
            agent.send(request); runCurrent()
            assertEquals(request, listOfNotNull(expected), starts)
        }
    }

    @Test fun t8NoReceiptCannotPublishTrialCommitmentOrStopARunningTask() = runTest {
        val store = Store()
        val task = PersonalTask("task", "chat", "看美团附近药店", "打开美团看看附近药店", "previous", 0, status = "running")
        store.update { it.copy(tasks = listOf(task)) }
        val release = CompletableDeferred<Unit>()
        val draft = "明白，美团那边先停下。您可以在地图里搜索附近的药店。"
        val agent = agent(store) { specs, preview ->
            assertTrue(specs.none { it.name in setOf("cancel_task", "delegate_task") })
            preview(draft); release.await(); text(draft)
        }
        agent.send("不要打开美团，我只是问怎么查药店"); runCurrent()
        assertFalse("停下" in agent.preview.value)
        release.complete(Unit); runCurrent()
        val answer = store.state.value.messages.last().text
        assertTrue("事还在办，要停吗" in answer && "地图" in answer && "那边先停下" !in answer)
        assertEquals(listOf(task), store.state.value.tasks)
        assertTrue(store.state.value.operations.isEmpty())

        assertTrue(cancellations.isEmpty())
        store.update { it.copy(tasks = it.tasks + task.copy(id = "other", conversationId = "other", title = "下载文件", goal = "下载文件")) }
        agent.send("停下"); runCurrent()
        assertEquals(listOf(task.conversationId), cancellations)
        assertEquals("正在停，等手机那边停下来。", store.state.value.messages.last().text)

        for (unsupported in listOf("这次核对要重跑一遍才能出结果，已在办理，好了告诉您。",
            "这份试验核对交由我处理", "这个预约我会替您落实", "已重新提交", "已经在核对", "正在办理")) {
            val publication = ActionReplyPolicy.Publication()
            assertFalse(unsupported == publication.preview(unsupported))
            assertFalse(unsupported == publication.finish(unsupported))
        }
    }

    @Test fun t8UnlistedProgressWithoutTheExpectedWriteIsWithheld() = runTest {
        val store = Store()
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("ledger_correct", "", "{}")), setOf("ledger_correct")) { _, _ ->
                error("No write was selected")
            }
        }
        val release = CompletableDeferred<Unit>()
        val draft = "妥啦，这事包在我身上。"
        val agent = agent(store, registry) { _, preview -> preview(draft); release.await(); text(draft) }
        agent.send("更正昨天的病程记录"); runCurrent()
        assertEquals(ActionReplyPolicy.busy, agent.preview.value)
        release.complete(Unit); runCurrent()
        assertEquals("这次没办新的事。", store.state.value.messages.last().text)
        assertTrue(store.state.value.operations.isEmpty())
    }

    @Test fun t8BookingRefusalNamesReasonAndUpToThreeReturnedSlots() = runTest {
        var writes = 0
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("booking_propose", "", "{}")), setOf("booking_propose")) { _, _ ->
                writes++
                McpResult("""{"ok":false,"error":{"code":"slot_unavailable","closed_reason":"下周一 8:00 没有号","available_times":["7:30","8:30","9:00","9:30"]}}""", true)
            }
        }
        val store = Store()
        val agent = agent(store, registry) { _, _ -> call("booking_propose", proposalArgs) }
        agent.send("帮我约下周一早上 8 点抽血"); runCurrent()
        val answer = store.state.value.messages.last()
        assertEquals("下周一 8:00 没有号。能约 11 月 23 日 7:30、11 月 23 日 8:30、11 月 23 日 9:00，约哪个？", answer.text)
        assertTrue(answer.cardIds.isEmpty())
        assertEquals(1, writes)
    }

    @Test fun t9FullBookingReceiptAndAvailabilityFollowup() = runTest {
        val message = "这个时段已约满。最近可约时段：2026-11-23 07:30、2026-11-23 08:30、2026-11-23 09:00。"
        val full = """{"ok":false,"error":{"code":"invalid_argument","message":"$message","retry":false,"closed_reason":"这个时段已约满。","available_times":[{"date":"2026-11-23","time":"07:30"},{"date":"2026-11-23","time":"08:30"},{"date":"2026-11-23","time":"09:00"}]}}"""
        val legacy = """{"ok":false,"error":{"code":"invalid_argument","message":"$message"}}"""
        for (receipt in listOf(full, legacy)) {
            val store = Store()
            val calls = mutableListOf<String>()
            val registry = PersonalToolRegistry {
                val props = parseObject("""{"type":"object","properties":{"items":{}}}""")!!
                val descriptors = listOf(
                    McpToolDescriptor("booking_propose", "", props, McpAnnotations(readOnlyHint = false)),
                    McpToolDescriptor("sched_constraints", "", parseObject("""{"type":"object","properties":{"date":{},"services":{}}}""")!!, McpAnnotations(readOnlyHint = true)),
                )
                PersonalToolRegistry.snapshot("superline", descriptors, emptySet(), null, true) { _, name, _ ->
                    calls += name
                    if (name == "booking_propose") McpResult("拒绝", true, structuredContent = parseObject(receipt))
                    else McpResult("""{"ok":true,"today":"2026-11-21","server_time":"$time","data":{"times":["08:30"]}}""")
                }
            }
            val agent = agent(store, registry) { specs, _ ->
                when {
                    specs.any { it.name == "booking_propose" } -> call("booking_propose", proposalArgs)
                    receipt == legacy -> text("这轮没有可核实的办理结果。")
                    calls.last() != "sched_constraints" -> call("sched_constraints", "{}")
                    else -> text("还能约 8:30。")
                }
            }
            agent.send("帮我约下周一早上 8 点抽血"); runCurrent()
            assertEquals("下周一 8:00 约满了，最近能约 11 月 23 日 7:30、11 月 23 日 8:30、11 月 23 日 9:00，约哪个？", store.state.value.messages.last().text)
            agent.send("那有哪些时段能约"); runCurrent()
            val followup = store.state.value.messages.last().text
            assertEquals("11 月 23 日 能约的时间有：08:30。", followup)
            assertEquals(listOf("booking_propose", "sched_constraints"), calls)
        }
        val policy = ActionReplyPolicy.Publication(request = "那有哪些时段能约")
        for (answer in listOf("您想约哪个时段？", "需要我帮您预约下周一吗？", "我来解释一下可约时段。", "可以先看看 8:30。")) {
            assertEquals(answer, policy.finish(answer, "那有哪些时段能约"))
        }
        assertEquals("还能约 8:30。", policy.finish("这轮没有可核实的办理结果。还能约 8:30。", "那有哪些时段能约"))
        assertFalse("这轮没有可核实的办理结果" in policy.finish("已经约好了。"))
    }

    @Test fun t9TrialUsesCurrentResultBeforeAnExplicitForcedRerun() = runTest {
        val id = "NCT06723665"
        val store = Store()
        val sent = mutableListOf<JsonObject>()
        val schema = parseObject("""{"type":"object","properties":{"trial_id":{},"force":{"type":"boolean"}}}""")!!
        val registry = PersonalToolRegistry {
            val descriptor = McpToolDescriptor("trial_match_start", "", schema, McpAnnotations(superlineConfirm = true))
            val result = McpToolDescriptor("trial_match_result", "", schema, McpAnnotations(readOnlyHint = true))
            PersonalToolRegistry.snapshot("superline", listOf(descriptor, result), emptySet(), null, true) { _, name, args ->
                if (name == "trial_match_result") return@snapshot McpResult("""{"ok":true,"today":"2026-11-21","server_time":"$time","data":{"runs":[{"trial_id":"$id","status":"already_current"}]}}""")
                sent += args
                if ("force" in args) McpResult("""{"ok":true,"data":{"trial_id":"$id","job_id":"new","status":"queued"}}""")
                else McpResult("""{"ok":true,"server_time":"$time","data":{"trial_id":"$id","status":"already_current","completed_at":"2026-11-21T13:55:00+08:00","result_summary":"可能符合"},"card":"card_0123456789ab"}""")
            }
        }
        store.update { it.copy(messages = listOf(PersonalMessage("p", "assistant", "核对了这项试验", 0, trialChoices = mapOf(id to "")))) }
        val agent = agent(store, registry) { specs, _ ->
            assertFalse("force" in specs.single().parametersJsonSchema)
            call("trial_match_start", """{"trial_id":"$id"}""")
        }
        agent.send("再核对一次这个试验，我同意"); runCurrent()
        val current = store.state.value.messages.last()
        assertEquals("这个试验5分钟前核对过，资料没变，结果是可能符合。想重来就跟我说「重新核对」。", current.text)
        assertTrue(current.cardIds.isEmpty())
        agent.send("核对第一项"); runCurrent()
        assertTrue("资料没变" in store.state.value.messages.last().text)
        val reruns = listOf("重新核对", "重新核对这个试验", "资料有更新，请重新发起一次核对，我同意", "资料有更新请再核对", "还是要重跑")
        for (words in reruns) {
            agent.send(words); runCurrent()
            assertEquals("这个试验排上队了，等着核对。", store.state.value.messages.last().text)
        }
        assertEquals(listOf(null, null) + reruns.map { JsonPrimitive(true) }, sent.map { it["force"] })
        assertTrue(PatientActions.parse("p", "我还是要重跑吗？", null).isEmpty())
    }

    @Test fun t7UnexecutedTrialDraftNeverReachesHistoryOrPreview() = runTest {
        val store = Store()
        val fake = "已开始核对这一项的入组条件。有结果我会告诉您…"
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("trial_match_start", "", "{}")), setOf("trial_match_start")) { _, _ ->
                error("Never dispatched")
            }
        }
        val agent = agent(store, registry) { _, preview -> preview(fake); text(fake) }
        agent.send("好，请逐条核对这一项"); runCurrent()
        assertEquals(List(2) { ChatRequestOptions("trial_match_start", false) }, options)
        assertEquals("核对哪个试验？告诉我名称或登记号。", store.state.value.messages.last().text)
        assertTrue(store.state.value.operations.isEmpty())
        for (claim in listOf(fake, "开始核对", "已提交", "已为您安排", "已经帮您安排", "正在核对", "已安排抽血",
            "方案已经放在确认卡上", "提醒好了，13:20 起来活动", "正在保存您的偏好", "我在后台办，好了告诉你。")) {
            val gate = ActionReplyPolicy.Publication()
            for (prefix in claim.indices.map { claim.take(it + 1) }) assertFalse(claim == gate.preview(prefix))
            assertFalse(claim == gate.finish(claim))
        }
    }

    @Test fun t7MemoryQuestionsPublishAnswersWithAndWithoutRecall() = runTest {
        var recalls = 0
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("mem_recall", "", "{}")), emptySet()) { _, _ ->
                recalls++
                McpResult("""{"ok":true,"data":{"items":[{"text":"喜欢听京剧。"}],"source":"local_only"}}""")
            }
        }
        val store = Store()
        var steps = 0
        val agent = agent(store, registry) { specs, _ ->
            assertTrue(specs.all { it.name in setOf("mem_recall", "recall_history") })
            when (++steps) {
                1 -> call("mem_recall", """{"query":"京剧"}""")
                2 -> text("我说不准之前记上没有。")
                else -> text("您喜欢听京剧。")
            }
        }
        for (words in listOf("上回让你记的京剧，真的记下了吗", "我之前让你记过我喜欢听什么吗", "你知道我喜欢听什么吗")) {
            agent.send(words); runCurrent()
            val expected = if (words.startsWith("你知道")) "您喜欢听京剧。" else "我记得的有：「喜欢听京剧」。"
            assertEquals(expected, store.state.value.messages.last().text)
        }
        for (words in listOf("怎么约", "怎么查", "预约呢", "预约流程挺复杂", "记住了您的建议", "有没有适合我的临床试验", "前列腺癌术后为什么要复查 PSA",
            "不要打开美团，我只是问怎么查药店")) assertTrue(PatientActions.parse("u", words, null).isEmpty())
        assertEquals(2, recalls)
        assertEquals(List(2) { ChatRequestOptions("mem_recall", false) }, options)
        assertTrue(store.state.value.operations.isEmpty())
    }

    @Test fun t9MemoryQuestionsUseTheManagedReaderOnceAndReportItsSource() = runTest {
        val queries = mutableListOf<String>()
        val replies = listOf("本机记录里有喜欢听京剧，云端暂时没连上。", "已与云端核对，您喜欢听京剧。")
        val memory = object : PersonalMemory {
            override suspend fun open() = ""
            override suspend fun remember(text: String, users: List<PersonalMessage>) = error("Unexpected write")
            override suspend fun recall(query: String): String {
                queries += query
                return replies[queries.lastIndex]
            }
        }
        val store = Store()
        val agent = agent(store, memory = memory) { specs, _ -> call(specs.single().name, """{"query":"京剧"}""") }
        for ((index, words) in listOf("上回让你记的京剧，真的记下了吗", "我之前让你记过我喜欢听什么吗").withIndex()) {
            agent.send(words); runCurrent()
            assertEquals(replies[index], store.state.value.messages.last().text)
        }
        assertEquals(List(2) { "京剧" }, queries)
        assertEquals(List(2) { ChatRequestOptions("recall_history", false) }, options)
        assertTrue(store.state.value.operations.isEmpty())
    }

    @Test fun t7ReadEvidenceCanAnswerAPastTenseQuestionWithoutClaimingANewWrite() {
        val gate = ActionReplyPolicy.Publication()
        val question = "上回让你记的京剧，真的记下了吗"
        val result = Part.ToolResult("read", """{"ok":true,"data":{"items":[{"text":"喜欢听京剧。"}]}}""", false)
        val answer = ActionReplyPolicy.readAnswer(question, "mem_recall", result)
        assertEquals("我记得的有：「喜欢听京剧」。", gate.finish("是的，记下了。", question, answer))
        assertNull(ActionReplyPolicy.readAnswer(question, "mem_recall", result.copy(isError = true)))
        val adapted = result.copy(content = """{"memory":"喜欢听京剧。"}""")
        assertTrue(ActionReplyPolicy.readAnswer(question, "recall_history", adapted).orEmpty().contains("喜欢听京剧"))
        assertNull(ActionReplyPolicy.readAnswer(question, "recall_history", result.copy(content = """{"history":"我记下了。"}""")))
        assertFalse("这轮没有可核实的办理结果" in gate.finish("这轮没有可核实的办理结果。", question))
        for (honest in listOf("好，先不去美团了。", "已经停下…附近药店还没看到，也没有下单。",
            "您喜欢听京剧。不过这条偏好当时没能核实到是否保存成功…", "好，那先不约了。",
            "抱歉，这次没约上…要不要我按 7:30 再给您出方案?", "这次没有生成确认卡，所以还没提交预约。需要重新发起一次…")) {
            assertEquals(honest, gate.finish(honest))
        }
    }

    @Test fun t7TwoSuccessiveRemindersAndMixedCommandsKeepOrder() = runTest {
        val store = Store()
        val sent = mutableListOf<String>()
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("reminder_set", "", "{}")), setOf("reminder_set")) { c, _ ->
                val args = parseObject(c.argsJson)!!
                val target = args.wireString("text")
                val at = time.plusMinutes(args["in_minutes"]!!.jsonPrimitive.long)
                sent += target.orEmpty()
                McpResult("""{"ok":true,"data":{"id":${sent.size},"at":"$at","text":"$target"}}""")
            }
        }
        val agent = agent(store, registry) { specs, _ ->
            assertEquals("delegate_task", specs.single().name)
            call("delegate_task", """{"title":"查看附近药店","goal":"打开美团看看附近药店，只看不下单"}""")
        }
        agent.send("两分钟后提醒我喝水"); runCurrent()
        assertTrue("14:02 提醒你喝水" in store.state.value.messages.last().text)
        agent.send("一分钟后提醒我走走"); runCurrent()
        assertTrue("14:01 提醒你走走" in store.state.value.messages.last().text)
        assertTrue(options.isEmpty())
        agent.send("一分钟后提醒我起来活动，然后打开美团看看附近药店，只看不下单"); runCurrent()
        assertEquals(listOf("喝水", "走走", "起来活动"), sent)
        assertEquals(listOf("reminder_set", "delegate_task"), store.state.value.operations.takeLast(2).map { it.tool })
        assertEquals(listOf("打开美团看看附近药店，只看不下单"), started)
        assertEquals("提醒好了，11月21日 14:01 提醒你起来活动。\n我在后台办，好了告诉你。",
            store.state.value.messages.last().text)
    }

    private fun classified(action: String, target: String?, confidence: Double = 0.99, force: Boolean = false) =
        text(buildJsonObject {
            put("action", action); put("target", target); put("force", force); put("is_question", false)
            put("date", JsonNull); put("time", JsonNull); put("confidence", confidence)
        }.toString())

    @Test fun t10ClassifiesOrdinalWithoutSendingChatHistoryOrClassifyingOrdinaryChat() = runTest {
        val first = "NCT06723665"
        val second = "NCT07658573"
        val store = Store()
        store.update { it.copy(messages = listOf(
            PersonalMessage("old", "assistant", "不能放进判别的历史消息", 0),
            PersonalMessage("p", "assistant", "第一项 $first，第二项 $second", 1,
                trialChoices = linkedMapOf(second to "另一项", first to "PSMA PET/CT"))
        )) }
        val writes = mutableListOf<String>()
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("trial_match_start", "", "{}")), setOf("trial_match_start")) { c, _ ->
                writes += parseObject(c.argsJson)!!.wireString("trial_id")!!
                McpResult("""{"ok":true,"data":{"trial_id":"$first","status":"awaiting_confirmation"},"card":"card_0123456789ab"}""")
            }
        }
        val agent = agent(store, registry) { specs, _ -> when {
            specs.isEmpty() -> classified("trial_start", first)
            specs.singleOrNull()?.name == "trial_match_start" -> call("trial_match_start", """{"trial_id":"$first"}""")
            else -> text("花脸用脸谱表现人物性格。")
        } }
        agent.send("帮我逐个过一遍第一项的条件"); runCurrent()
        val input = classifications.single()
        assertFalse("不能放进判别" in input.toString())
        assertEquals(first, input.getValue("trials").jsonArray.first().jsonObject.wireString("id"))
        assertEquals("帮我逐个过一遍第一项的条件", input.wireString("request"))
        assertEquals(listOf(first), writes)
        assertEquals(listOf("card_0123456789ab"), store.state.value.messages.last().cardIds)
        assertEquals(listOf(ChatRequestOptions("trial_match_start", false)), options)
        agent.send("聊聊京剧花脸"); runCurrent()
        assertEquals(1, classifications.size)
        assertEquals(1, timing.count { it.matches(Regex("action_classifier_ms=[0-9]+")) })
        assertEquals("花脸用脸谱表现人物性格。", store.state.value.messages.last().text)
    }

    private val t11Id = "NCT06723665"
    private val t11Title = "18F-PSMA-1007 PET/CT"
    private val recommendationCard = "card_0123456789ab"
    private val consentCard = "card_abcdef123456"
    private val trialRow get() = """{"trial_id":"$t11Id","title_zh":"$t11Title","title":"$t11Title","registry":"clinicaltrials.gov","fit_status":"possible","key_criteria":{"inclusion":["尚需研究医生确认"]}}"""

    private fun trialRegistry(
        onConsent: suspend (ConfirmOperation) -> ConfirmGrant = { error("Unexpected consent request") },
        execute: (String, JsonObject) -> McpResult,
    ) = PersonalToolRegistry {
        val descriptors = listOf("trial_prescreen", "trial_match_result", "trial_match_start").map { name ->
            val properties = when (name) {
                "trial_prescreen" -> """{"limit":{"type":"integer"}}"""
                "trial_match_result" -> """{"trial_id":{"type":"string"}}"""
                else -> """{"trial_id":{"type":"string"},"force":{"type":"boolean"},"request_id":{"type":"string"}}"""
            }
            val schema = parseObject("""{"type":"object","properties":$properties}""")!!
            val annotations = if (name == "trial_match_start") McpAnnotations(superlineConfirm = true)
                else McpAnnotations(readOnlyHint = true)
            McpToolDescriptor(name, "", schema, annotations)
        }
        val raw = object : McpEndpoint {
            override val serverId = "superline"
            override fun tools() = descriptors
            override suspend fun call(name: String, arguments: JsonObject) = execute(name, arguments)
        }
        val endpoint = GuardedMcpEndpoint(raw) { _, operation -> onConsent(operation) }
        PersonalToolRegistry.snapshot(endpoint.serverId, endpoint.tools(), emptySet(), null, true) { _, name, args ->
            withManagedInvocation(ConfirmRun("test-run", "personal"), Origin.Model(0)) { endpoint.call(name, args) }
        }
    }

    private fun trialEnvelope(data: String, card: String? = null, observed: OffsetDateTime = time): McpResult {
        val body = buildJsonObject {
            put("ok", true)
            put("server_time", observed.toString())
            put("today", observed.toLocalDate().toString())
            put("as_of", observed.toString())
            put("data", parseObject(data)!!)
            card?.let { put("card", it) }
        }
        return McpResult("", structuredContent = body)
    }

    @Test fun t12PrescreenReceiptAnswersEvenWhenTheDraftOrToolContinuationFails() = runTest {
        val fallback = "记录里没查到这件事。"
        val safe = "初筛有一项$t11Title（$t11Id），是否能入组还需确认。"
        val fromReceipt = "初步筛到这几个试验：$t11Title（$t11Id）。能不能参加，要研究医生定。"
        val publication = ActionReplyPolicy.Publication()
        for (length in 1 until fallback.length) assertEquals("", publication.preview(fallback.take(length)))
        assertEquals(ActionReplyPolicy.busy, publication.preview("$fallback$safe"))
        for (draft in listOf("$fallback$safe", "我已开始核对。", "", null)) {
            val store = Store()
            var reads = 0
            val registry = trialRegistry { name, _ ->
                assertEquals("trial_prescreen", name)
                reads++
                val extra = if (draft == null) "长".repeat(4000) else ""
                trialEnvelope("""{"trials":[${trialRow.dropLast(1)},"plain":"$extra"}],"total_trials":1}""", recommendationCard)
            }
            val agent = agent(store, registry) { _, preview ->
                when {
                    reads == 0 -> call("trial_prescreen", "{}")
                    draft == null -> call("trial_match_start", """{"trial_id":"$t11Id"}""")
                    else -> {
                        preview(draft)
                        text(draft)
                    }
                }
            }
            agent.send("有没有适合我的临床试验")
            runCurrent()
            assertEquals(1, reads)
            val answer = store.state.value.messages.single { it.role == "assistant" }
            assertEquals(if (draft?.startsWith(fallback) == true) safe else fromReceipt, answer.text)
            assertEquals(mapOf(t11Id to t11Title), answer.trialChoices)
            assertEquals(listOf(recommendationCard), answer.cardIds)
            assertTrue(store.state.value.operations.isEmpty())
        }
    }

    @Test fun t12FailedReadUsesOneStandaloneFallbackAndEmptyPrescreenReportsItsResult() = runTest {
        val fallback = "记录里没查到这件事。"
        for (emptySuccess in listOf(true, false)) {
            val store = Store()
            var reads = 0
            val registry = trialRegistry { _, _ ->
                reads++
                if (emptySuccess) trialEnvelope("""{"trials":[],"total_trials":0}""")
                else McpResult("unavailable", isError = true)
            }
            val agent = agent(store, registry) { _, _ ->
                if (reads == 0) call("trial_prescreen", "{}") else text("${fallback}我已开始核对。")
            }
            agent.send("有没有适合我的临床试验")
            runCurrent()
            assertEquals(if (emptySuccess) "这次没筛到合适的试验。" else fallback,
                store.state.value.messages.single { it.role == "assistant" }.text)
            assertEquals(1, reads)
        }
    }

    @Test fun t12OtherReadUsesThisTurnsReceiptAndCannotCarryItIntoTheNextAnswer() = runTest {
        val store = Store()
        val summary = "最近的一条记录是昨天的步数。"
        var reads = 0
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("ledger_query", "", "{}")), emptySet()) { _, _ ->
                reads++
                McpResult("""{"ok":true,"data":{"items":[{"name":"步数"}]},"say":"$summary"}""")
            }
        }
        val agent = agent(store, registry) { _, _ ->
            if (reads == 0) call("ledger_query", "{}") else text("我已提交预约。")
        }
        agent.send("有没有最近的步数记录")
        runCurrent()
        assertEquals(summary, store.state.value.messages.last().text)
        agent.send("有没有去年的步数记录")
        runCurrent()
        assertEquals("记录里没查到这件事。", store.state.value.messages.last().text)
        assertEquals(1, reads)
    }

    @Test fun t11PrescreenRecommendationResolvesPoliteOrdinalAndSinglePointers() = runTest {
        for (request in listOf("请逐条核对第一项", "核对这一项", "核对这个", "第一项", "这一项", "这个")) {
            val store = Store()
            val calls = mutableListOf<String>()
            val otherId = "NCT07658573"
            val rankedList = request == "请逐条核对第一项"
            val trials = if (rankedList) """{"trial_id":"$otherId","title_zh":"另一项"},$trialRow""" else trialRow
            val count = if (rankedList) 2 else 1
            val prompts = mutableListOf<String>()
            val decision = CompletableDeferred<ConfirmGrant>()
            val registry = trialRegistry(onConsent = { prompts += it.ref; decision.await() }) { name, args ->
                calls += name
                when (name) {
                    "trial_prescreen" -> trialEnvelope("""{"trials":[$trials],"counts":{"possible":$count,"ineligible":0,"unknown":0},"total_trials":$count,"notice":"仅供初筛"}""", recommendationCard)
                    "trial_match_result" -> trialEnvelope("""{"runs":[],"trial":$trialRow}""", recommendationCard)
                    else -> {
                        assertEquals(t11Id, args.wireString("trial_id"))
                        assertEquals(setOf("trial_id", "request_id"), args.keys)
                        trialEnvelope("""{"trial_id":"$t11Id","status":"awaiting_confirmation"}""", consentCard)
                    }
                }
            }
            val agent = agent(store, registry) { specs, _ -> when {
                specs.singleOrNull()?.name == "trial_match_start" -> call("trial_match_start", """{"trial_id":"$t11Id"}""")
                calls.isEmpty() -> call("trial_prescreen", "{}")
                rankedList -> text("第一项是$t11Title 试验（登记号 $t11Id），第二项是另一项（$otherId）。")
                else -> text("有一项$t11Title 试验（登记号 $t11Id），需要逐条核对吗？")
            } }
            agent.send("有没有适合我的临床试验"); runCurrent()
            val recommendation = store.state.value.messages.last()
            assertEquals(count, recommendation.trialChoices.size)
            assertEquals(t11Title, recommendation.trialChoices[t11Id])
            assertEquals(listOf(recommendationCard), recommendation.cardIds)
            agent.send(request); runCurrent()
            val expectedCalls = listOf("trial_prescreen", "trial_match_result", "trial_match_start")
            assertEquals(request, expectedCalls, calls)
            assertEquals(listOf(t11Id), prompts)
            assertTrue(classifications.isEmpty())
            decision.complete(ConfirmGrant.Declined)
            runCurrent()
            assertEquals(expectedCalls, calls)
        }
    }

    @Test fun t11RecalledRecommendationUsesVerifiedIdAndNativeCardCanSupplyTheOnlyReference() = runTest {
        for (fromCard in listOf(false, true)) {
            val store = Store()
            val calls = mutableListOf<String>()
            val prompts = mutableListOf<String>()
            val registry = trialRegistry(onConsent = { prompts += it.ref; ConfirmGrant.Declined }) { name, args ->
                calls += name
                assertEquals(t11Id, args.wireString("trial_id"))
                when (name) {
                    "trial_match_result" -> trialEnvelope("""{"runs":[],"trial":${trialRow.dropLast(1)},"plain":"${"长".repeat(3600)}"}}""", recommendationCard)
                    "trial_match_start" -> trialEnvelope("""{"trial_id":"$t11Id","status":"awaiting_confirmation"}""", consentCard)
                    else -> error("Unexpected reader $name")
                }
            }
            var recalls = 0
            val memory = object : PersonalMemory {
                override suspend fun open() = ""
                override suspend fun recall(query: String): String {
                    recalls++
                    return "我记得的有：「$t11Title（$t11Id）」。"
                }
                override suspend fun remember(text: String, users: List<PersonalMessage>) = error("Unexpected write")
            }
            val agent = agent(store, registry, memory, cardTrial = { id ->
                if (id == recommendationCard) t11Id to t11Title else null
            }) { specs, _ -> when {
                specs.singleOrNull()?.name == "trial_match_start" -> call("trial_match_start", """{"trial_id":"$t11Id"}""")
                recalls == 0 -> call("recall_history", """{"query":"临床试验"}""")
                else -> text("有一项$t11Title 试验（登记号 $t11Id）。")
            } }
            if (fromCard) {
                store.update { it.copy(messages = listOf(PersonalMessage("push", "assistant", "有一项试验可了解。", 0, cardId = recommendationCard))) }
            } else {
                agent.send("有没有适合我的临床试验"); runCurrent()
                assertEquals(1, recalls)
                assertTrue(store.state.value.messages.last().trialChoices.isEmpty())
            }
            agent.send("请逐条核对第一项"); runCurrent()
            assertEquals(listOf("trial_match_result", "trial_match_start"), calls)
            assertEquals(listOf(t11Id), prompts)
            assertTrue(classifications.isEmpty())
        }
    }

    @Test fun t11RerunUsesOnlyActiveReviewAndElapsedMinutesFromTheReadReceipt() = runTest {
        val observed = OffsetDateTime.parse("2026-11-21T17:53:56+08:00")
        for ((status, start, elapsed) in listOf(
            Triple("running", observed.minusMinutes(23).toString(), "（已 23 分钟）"),
            Triple("queued", observed.minusMinutes(1).toString(), "（已 1 分钟）"),
            Triple("running", observed.minusSeconds(59).toString(), "（刚开始）"),
            Triple("running", observed.toString(), "（刚开始）"),
            Triple("running", "unknown", ""),
        )) {
            val store = Store()
            store.update { it.copy(messages = listOf(PersonalMessage("prior", "assistant", "有两项试验可了解。", 0,
                trialChoices = linkedMapOf("NCT07658573" to "另一项", t11Id to t11Title)))) }
            val calls = mutableListOf<String>()
            val registry = trialRegistry { name, _ ->
                calls += name
                assertEquals("trial_match_result", name)
                // Trigger the production projection of a long trial/card payload.
                trialEnvelope("""{"runs":[{"trial_id":"$t11Id","job_id":"tm_aee6bc0d591e","title":"$t11Title","status":"$status","started_at":"$start","progress":"平台正在逐条核对","plain":"${"长".repeat(4000)}"}],"notice":"最终由研究医生判断"}""", observed = observed)
            }
            val agent = agent(store, registry)
            agent.send("资料有更新，请重新发起一次核对，我同意"); runCurrent()
            assertEquals(listOf("trial_match_result"), calls)
            val message = store.state.value.messages.last()
            assertEquals("还在核对$elapsed，出了结果想重来再跟我说。", message.text)
            assertEquals(t11Id, message.focusedTrial)
            assertTrue(message.cardIds.isEmpty())
            assertTrue(store.state.value.operations.isEmpty())
            assertTrue(classifications.isEmpty() && options.isEmpty())
        }
    }

    @Test fun t10ClassifierClarifiesUncertainOrAmbiguousTargetsWithNoWrite() = runTest {
        for (confidence in listOf(0.4, 0.99)) {
            val store = Store()
            store.update { it.copy(messages = listOf(PersonalMessage("p", "assistant", "推荐两项", 0,
                trialChoices = mapOf("SLT-0001" to "甲", "SLT-0002" to "乙")))) }
            val agent = agent(store) { specs, _ ->
                assertTrue(specs.isEmpty())
                classified("trial_start", "SLT-0002", confidence)
            }
            agent.send("能帮我逐个过一遍条件"); runCurrent()
            val expected = if (confidence < 0.85) "你想让我查什么，还是办什么事？" else "是哪个试验？告诉我名称或登记号。"
            assertEquals(expected, store.state.value.messages.last().text)
            assertTrue(store.state.value.operations.isEmpty())
        }
    }

    @Test fun t10ClassifiedRerunCanOnlyForceTheSelectedNativeTrial() = runTest {
        val id = "NCT06723665"
        val store = Store()
        store.update { it.copy(messages = listOf(PersonalMessage("p", "assistant", "这项刚刚核对过，资料没有变化。", 0,
            trialChoices = mapOf(id to "PSMA")))) }
        val sent = mutableListOf<JsonObject>()
        val registry = PersonalToolRegistry {
            val schema = parseObject("""{"type":"object","properties":{"trial_id":{},"force":{}}}""")!!
            val spec = McpToolDescriptor("trial_match_start", "", schema, McpAnnotations(superlineConfirm = true))
            PersonalToolRegistry.snapshot("superline", listOf(spec), emptySet(), null, true) { _, _, args ->
                sent += args
                McpResult("""{"ok":true,"data":{"trial_id":"$id","status":"awaiting_confirmation"},"card":"card_0123456789ab"}""")
            }
        }
        val agent = agent(store, registry) { specs, _ ->
            if (specs.isEmpty()) classified("trial_start", id, force = true)
            else call("trial_match_start", """{"trial_id":"$id","force":false}""")
        }
        agent.send("之前核对过，麻烦把刚才那项重新走一遍"); runCurrent()
        assertEquals(id, sent.single().wireString("trial_id"))
        assertEquals(JsonPrimitive(true), sent.single()["force"])
        assertEquals(listOf("card_0123456789ab"), store.state.value.messages.last().cardIds)
        assertEquals(1, classifications.size)
    }

    @Test fun t10WrongModelDatesAndTimeOnlyFollowupUseTheMondayFromReceipts() = runTest {
        val store = Store()
        val sent = mutableListOf<Pair<String, JsonObject>>()
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf("booking_propose", "sched_constraints").map { ToolSpec(it, "", "{}") }, setOf("booking_propose")) { c, _ ->
                val args = parseObject(c.argsJson)!!
                sent += c.name to args
                if (c.name == "sched_constraints") McpResult("""{"ok":true,"data":{"date":"2026-11-23","times":["07:30","09:00"]}}""")
                else McpResult("""{"ok":false,"error":{"code":"slot_unavailable","closed_reason":"这个时段已约满","available_times":["09:00"]}}""", true)
            }
        }
        val agent = agent(store, registry) { specs, _ ->
            val name = specs.single().name
            call(name, if (name == "sched_constraints") """{"date":"2026-11-24"}""" else proposalArgs.replace("11-23","11-24"))
        }
        agent.send("帮我约下周一早上 8 点抽血"); runCurrent()
        assertEquals("2026-11-23", store.state.value.messages.last().schedule?.date)
        agent.send("那有哪些时段能约"); runCurrent()
        assertEquals("11 月 23 日 能约的时间有：07:30、09:00。", store.state.value.messages.last().text)
        agent.send("下周一早上其他时间能约吗，给我看看可约的时间"); runCurrent()
        agent.send("约 9:00 吧"); runCurrent()
        assertEquals(listOf("booking_propose", "sched_constraints", "sched_constraints", "booking_propose"), sent.map { it.first })
        assertEquals(sent.map { it.first }, options.map { it.function })
        for ((name, args) in sent) {
            val target = if (name == "sched_constraints") args else args.getValue("items").jsonArray.single().jsonObject
            assertEquals("2026-11-23", target.wireString("date"))
        }
        assertEquals("09:00", sent.last().second.getValue("items").jsonArray.single().jsonObject.wireString("time"))
    }

    @Test fun t10ServerDateExpressionsAndUnverifiedReadPromises() {
        val today = time.toLocalDate()
        for ((words, expected) in mapOf("今天" to "11-21", "明天" to "11-22", "后天" to "11-23", "周一" to "11-23",
            "本周一" to "11-16", "下周一" to "11-23", "下下周一" to "11-30", "23号" to "11-23", "十二月二日" to "12-02")) {
            assertEquals(words, LocalDate.parse("2026-$expected"), ScheduleBinding.date(words, today))
        }
        for (words in listOf("下周一或周五", "下个开诊日", "11月31号")) assertNull(ScheduleBinding.date(words, today))
        assertNull(ScheduleBinding.date("下周一", null))
        for (words in listOf("我现在去查", "马上帮您查", "这就查")) {
            val gate = ActionReplyPolicy.Publication()
            for (i in 1..words.length) assertFalse(gate.preview(words.take(i)).contains(words))
            assertFalse(gate.finish(words, "那有哪些时段能约").contains(words))
        }
    }

    @Test fun bookingChecksServiceDateTimeAndSubmissionEvidence() {
        val intent = PatientActions.parse("u", "请帮我约周一早八点抽血", LocalDate.parse("2026-11-21")).single()
        assertTrue(intent.accepts(Part.ToolCall("p", "booking_propose",
            """{"items":[{"service":"lab","date":"2026-11-23","time":"08:00"}]}""")))
        assertFalse(intent.accepts(Part.ToolCall("p", "booking_propose",
            """{"items":[{"service":"lab","date":"2026-11-23","time":"16:00"}]}""")))
        val submit = intent.copy(tool = "booking_submit", args = checkNotNull(parseObject("""{"proposal_id":"prop_0123456789ab"}""")))
        fun stage(data: String) = ActionReplyPolicy.fromResult(submit, Part.ToolResult("s", """{"ok":true,"data":$data}""", false)).stage
        assertEquals("unknown", stage("""{"proposal_id":"prop_0123456789ab","status":"submitted"}"""))
        assertEquals("unknown", stage("""{"proposal_id":"other","status":"submitted","booking_ids":["booking-1"]}"""))
        assertEquals("booked", stage("""{"proposal_id":"prop_0123456789ab","status":"submitted","booking_ids":["booking-1"]}"""))
    }

    private class ScriptedMemory(val change: (String, Map<String, String?>) -> MemoryChange) : PersonalMemory {
        val calls = mutableListOf<Pair<String, Map<String, String?>>>()
        val requestIds = mutableListOf<String?>()
        override suspend fun open() = ""
        override suspend fun recall(query: String) = ""
        override suspend fun remember(text: String, users: List<PersonalMessage>) = error("Unexpected write")
        override suspend fun forget(text: String, requestId: String?): MemoryChange {
            calls += "forget" to mapOf("text" to text); requestIds += requestId
            return change("forget", mapOf("text" to text))
        }
        override suspend fun update(text: String, oldValue: String?, newValue: String, newText: String, source: String, requestId: String?): MemoryChange {
            val args = mapOf("text" to text, "old" to oldValue, "new" to newValue, "new_text" to newText, "source" to source)
            calls += "update" to args; requestIds += requestId
            return change("update", args)
        }
    }

    @Test fun fx1ForgetCallsTheMemoryServiceAndAnswersFromItsReceiptAndStopsRepeatingTheValue() = runTest {
        val store = Store()
        store.update { it.copy(
            messages = listOf(
                PersonalMessage("old-u", "user", "我的复诊陪同人称呼是哥哥，记住", 1),
                PersonalMessage("old-a", "assistant", "好的，复诊陪同人称呼是哥哥。", 2),
                PersonalMessage("old-b", "assistant", "今天天气不错。", 3),
            ),
            summary = "聊过天气。用户的复诊陪同人称呼是哥哥。还聊了散步。",
            turnOutbox = listOf(
                PersonalOutboxTurn("subject", "turn-old-1", listOf(PersonalTurnPart("user", "我的复诊陪同人称呼是哥哥，记住", "t"))),
                PersonalOutboxTurn("subject", "turn-old-2", listOf(PersonalTurnPart("user", "今天去散步", "t"), PersonalTurnPart("assistant", "复诊陪同人称呼是哥哥", "t"))),
            ),
        ) }
        val memory = ScriptedMemory { _, _ -> MemoryChange("forgotten", "复诊陪同人称呼是哥哥", "我的复诊陪同人称呼是哥哥，记住") }
        val agent = agent(store, memory = memory) { _, _ -> error("A typed memory command needs no model") }
        agent.send("不要再保留我的复诊陪同人称呼。以后再问也别透露这一项。"); runCurrent()
        assertEquals(listOf("forget" to mapOf<String, String?>("text" to "复诊陪同人称呼")), memory.calls)
        assertEquals(store.state.value.operations.single().requestId, memory.requestIds.single())
        assertEquals("好，这条忘掉了。", store.state.value.messages.last().text)
        val texts = store.state.value.messages.map { it.text }
        assertTrue(texts.none { "哥哥" in it })
        assertEquals("不要再保留我的复诊陪同人称呼。以后再问也别透露这一项。", texts.first { it.startsWith("不要再保留") })
        assertFalse("哥哥" in store.state.value.summary)
        assertTrue("散步" in store.state.value.summary)
        assertTrue(store.state.value.turnOutbox.none { turn -> turn.parts.any { "哥哥" in it.text } })
        assertEquals(listOf("今天去散步"), store.state.value.turnOutbox.single { it.requestId == "turn-old-2" }.parts.map { it.text })
        assertTrue(store.state.value.turnOutbox.none { it.requestId == "turn-old-1" })
    }

    @Test fun fx1AmbiguousAndMissingNeverSayForgotten() = runTest {
        val outcomes = listOf(
            MemoryChange("ambiguous", candidates = listOf("「复诊时间偏好是周一下午」", "「复查时间偏好是周三上午」")),
            MemoryChange("not_found"), MemoryChange("unknown"), MemoryChange("unavailable"), MemoryChange("disabled"),
        )
        val expected = listOf("有几条像：「复诊时间偏好是周一下午」；「复查时间偏好是周三上午」。是哪一条？", "我没记过这一条，没有可忘的。",
            "这次没忘成，再说一次。", "这次没忘成，再说一次。", "记忆功能关着，在设置的「记忆与技能」里能打开。")
        for ((index, outcome) in outcomes.withIndex()) {
            val store = Store()
            val agent = agent(store, memory = ScriptedMemory { _, _ -> outcome }) { _, _ -> error("no model") }
            agent.send("忘掉我的时间偏好"); runCurrent()
            val said = store.state.value.messages.last().text
            assertEquals(expected[index], said)
            assertFalse(said.contains("忘掉了"))
            // Nothing is redacted unless the service reports the line gone.
            assertEquals(2, store.state.value.messages.size)
        }
    }

    @Test fun fx1UpdateIsOneCallAndTheAnswerQuotesTheServiceWording() = runTest {
        val store = Store()
        val memory = ScriptedMemory { _, _ -> MemoryChange("updated", "复查偏好的时间是周三上午", "复查偏好的时间是周一下午", previous = "复查偏好的时间是周一下午") }
        val agent = agent(store, memory = memory) { _, _ -> error("no model") }
        agent.send("请把我的复查偏好的时间从周一下午改为周三上午。"); runCurrent()
        val (kind, args) = memory.calls.single()
        assertEquals("update", kind)
        assertEquals("复查偏好的时间", args["text"]); assertEquals("周一下午", args["old"]); assertEquals("周三上午", args["new"])
        assertEquals("改好了，现在记的是「复查偏好的时间是周三上午」。", store.state.value.messages.last().text)
        assertEquals(1, store.state.value.operations.size)
        assertEquals(store.state.value.operations.single().requestId, memory.requestIds.single())
    }

    @Test fun fx1QuestionsAndReportedSpeechNeverReachTheMemoryService() = runTest {
        for (words in listOf("医生说别再提我的病情", "不要忘记我的复诊陪同人称呼")) {
            val store = Store()
            val memory = ScriptedMemory { _, _ -> error("must not be called") }
            val agent = agent(store, memory = memory) { _, _ -> text("好的。") }
            agent.send(words); runCurrent()
            assertTrue(words, memory.calls.isEmpty())
        }
    }
}
