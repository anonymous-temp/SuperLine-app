package com.superline.core.personal

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.cap.mcp.McpToolDescriptor
import com.wangzan101.mika.core.cap.mcp.McpAnnotations
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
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
    private val started = mutableListOf<String>()
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) { started += goal }
        override fun revise(conversationId: String, instruction: String) = error("Unexpected revision")
        override fun cancel(conversationId: String) = error("Unexpected cancellation")
        override fun remember(text: String, quote: String) = error("Unexpected local memory")
        override fun memory() = ""
    }
    private fun TestScope.agent(
        store: Store, registry: PersonalToolRegistry? = null, memory: PersonalMemory? = null,
        reply: suspend (List<ToolSpec>, (String) -> Unit) -> ModelReply = { _, _ -> error("Unexpected generation") },
    ): PersonalAgent {
        val client = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
                error("Expected streaming")
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) =
                reply(tools, onText)
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions, onText: (String) -> Unit): ModelReply {
                this@ActionTurnTest.options += options
                return reply(tools, onText)
            }
        }
        return PersonalAgent(store, backgroundScope, { client }, actions, promptContext = context,
            toolRegistry = registry, serverMemory = memory, actionOwner = { "subject" })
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
        assertTrue(store.state.value.messages.last().text.contains("14:01 提醒您起来活动"))
        agent.send("两分钟后提醒喝水，一分钟后提醒走走"); runCurrent()
        val partial = store.state.value.messages.last().text
        assertTrue(partial.contains("14:02 提醒您喝水"))
        assertTrue(partial.contains("没设上“走走”"))
        assertEquals(listOf(1, 2, 1), sent.map { it.getValue("in_minutes").jsonPrimitive.int })
        assertEquals(3, sent.map { it["request_id"] }.distinct().size)
        assertEquals(2, store.state.value.operations.map { it.source }.distinct().size)
        agent.send("一分钟后提醒我"); runCurrent()
        assertTrue(store.state.value.messages.last().text.contains("提醒什么"))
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
        assertEquals("正在保存您的偏好。", store.state.value.messages.last().text)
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
                assertTrue(answer.startsWith("已交给手机任务"))
            } else assertTrue(answer.contains("没能启动"))
            agent.send("不要打开美团，我只是问怎么查药店"); runCurrent()
            assertEquals(if (works) 1 else 0, store.state.value.tasks.size)
            assertEquals(2, requests)
        }
        for (wordsWithoutConsent in listOf("如果一分钟后提醒我喝水", "我说的是‘提醒我’，现在别设", "先别办，帮我约抽血")) {
            assertTrue(PatientActions.parse("x", wordsWithoutConsent, null).isEmpty())
        }
    }

    @Test fun compoundRequestsShareOneRepairAndKeepDistinctTargets() = runTest {
        val store = Store()
        val agent = agent(store) { _, _ -> text("好的") }
        agent.send("打开美团看看附近药店，然后记住我喜欢京剧"); runCurrent()
        assertEquals(listOf("delegate_task", "delegate_task", "remember"), options.map { it.function })
        assertTrue(store.state.value.operations.isEmpty())
        val answer = store.state.value.messages.last().text
        assertTrue(answer.contains("没能启动手机任务") && answer.contains("没能保存这条偏好"))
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
            assertEquals("trial_match_start", specs.single().name)
            call("trial_match_start", """{"trial_id":"$trial"}""")
        }
        agent.send("再试一次"); runCurrent()
        assertEquals(listOf("trial_match_result", "trial_match_start"), calls)
        assertTrue(store.state.value.messages.last().text.contains("已排队"))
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
        assertTrue(store.state.value.messages.last().text.contains("没有可核实"))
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
        assertTrue(store.state.value.messages.last().text.contains("暂时无法确认"))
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
        assertTrue(store.state.value.messages.last().text.contains("没有可核实"))
        assertTrue(store.state.value.operations.isEmpty())
        assertTrue(store.state.value.turnOutbox.isEmpty())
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
}
