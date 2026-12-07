package com.wangzan101.mika.core.personal

import com.superline.core.personal.PersonalToolRegistry
import com.superline.core.personal.PatientSnapshot
import com.superline.core.personal.PersonalPromptContext
import com.superline.core.personal.PersonalMemory
import com.superline.core.mcp.withoutConfirmationSchema
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.cap.mcp.mcpToolDescriptor
import com.wangzan101.mika.core.model.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PersonalAgentTest {
    private class Store(initial: PersonalState = PersonalState()) : PersonalStore {
        override val state = MutableStateFlow(initial)
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }
    private class Actions : PersonalActions {
        val started = mutableListOf<Pair<String, String>>()
        val titles = mutableListOf<String>()
        val briefs = mutableListOf<String?>()
        val revised = mutableListOf<Pair<String, String>>()
        val answers = mutableListOf<Triple<String, String, String>>()
        override fun start(conversationId: String, goal: String) { started += conversationId to goal }
        override fun start(conversationId: String, goal: String, title: String) {
            titles += title
            start(conversationId, goal)
        }
        override fun start(conversationId: String, goal: String, title: String, brief: String?) {
            briefs += brief
            start(conversationId, goal, title)
        }
        override fun revise(conversationId: String, instruction: String): String { revised += conversationId to instruction; return "已补充" }
        val passed = mutableListOf<Triple<String, String, String>>()
        var takes = true
        override fun passOn(conversationId: String, messageId: String, text: String): Boolean {
            passed += Triple(conversationId, messageId, text)
            return takes
        }
        override suspend fun answer(conversationId: String, requestId: String, text: String): Boolean {
            answers += Triple(conversationId, requestId, text)
            return true
        }
        override fun cancel(conversationId: String) = "已请求停止"
        override fun remember(text: String, quote: String) = "已记住"
        override fun memory() = ""
    }
    private class Model(contextTokens: Int = 128_000, val block: suspend (List<Message>) -> ModelReply) : ChatModel {
        override val capabilities = Capabilities(true, false, contextTokens, false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = block(messages)
    }
    private fun text(value: String) = ModelReply(listOf(Part.Text(value)), StopReason.EndTurn, null)
    private fun call(id: String, name: String, args: String) = ModelReply(listOf(Part.ToolCall(id, name, args)), StopReason.ToolUse, null)
    private fun flatten(messages: List<Message>) = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }

    @Test fun managedDailyBudgetIsAnOrdinaryAssistantReply() = runTest {
        val store = Store()
        val notice = "今天的使用额度已用完，明天会自动恢复。"
        var calls = 0
        val model = Model {
            calls++
            throw ModelError.ManagedDailyBudgetExhausted(notice)
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions())
        agent.send("你好")
        runCurrent()

        val messages = store.state.value.messages
        assertEquals(1, calls)
        assertEquals(listOf("user", "assistant"), messages.map { it.role })
        assertEquals(notice, messages.last().text)
        assertFalse(messages.last().error)
        assertTrue(messages.first().handled)
    }

    @Test fun managedChatAnswersOnlyTheMatchingPendingQuestionWithVerbatimUserText() = runTest {
        val task = PersonalTask("task", "run", "设置闹钟", "设置闹钟", "source", 0,
            status = "needs_you", detail = "请先关闭时钟。", inputRequestId = "live-question")
        val store = Store(PersonalState(tasks = listOf(task)))
        val actions = Actions()
        var request = "expired-question"
        val model = Model { history ->
            if (history.last().role == Role.User) call("answer", "answer_task", """{"task_id":"task","request_id":"$request"}""")
            else text("收到。")
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, actions, managedTasks = true)
        agent.send("我关掉了。")
        runCurrent()
        assertTrue(actions.answers.isEmpty())

        request = "live-question"
        agent.send("闹钟 App 我关掉了，你再设一下。")
        runCurrent()
        assertEquals(listOf(Triple("run", request, "闹钟 App 我关掉了，你再设一下。")), actions.answers)
        assertTrue(actions.revised.isEmpty())
    }

    // superline: Drive the overview through a real personal turn with a v2 catalogue and JSON text result.
    @Test fun overviewUsesOneReadWithoutOpeningMemoryAndAttachesOnlyResultCards() = runTest {
        val descriptors = listOf("health_overview", "patient_snapshot").map { name ->
            mcpToolDescriptor(Json.parseToJsonElement(
                """{"name":"$name","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}"""
            ).jsonObject)
        }
        val id = "card_0123456789ab"
        val calls = mutableListOf<String>()
        val registry = PersonalToolRegistry {
            PersonalToolRegistry.snapshot("superline", descriptors, emptySet(), null, true) { _, name, _ ->
                calls += name
                McpResult("""{"ok":true,"server_time":"2026-11-19T09:00:00+08:00","today":"2026-11-19",
                    "data":{"summary":"已取到记录"},"cards":["$id","task_invalid","$id"]}""")
            }
        }
        val memory = object : PersonalMemory {
            override suspend fun open() = error("Unexpected cold memory read")
            override suspend fun remember(text: String, users: List<PersonalMessage>) = error("Unexpected write")
            override suspend fun recall(query: String) = error("Unexpected recall")
        }
        val store = Store()
        val fetched = mutableListOf<String>()
        val model = Model { history ->
            if (history.last().role == Role.User) call("overview", "health_overview", "{}")
            else text("已取到记录。superline-card card_000000000000")
        }
        val context = PersonalPromptContext("人设", "", PatientSnapshot { "摘要" }, { true }) { null }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions(), promptContext = context,
            serverMemory = memory, toolRegistry = registry, onCard = { fetched += it })
        agent.send("最近身体情况怎么样？")
        runCurrent()
        assertEquals(listOf("health_overview"), calls)
        assertEquals("已取到记录。", store.state.value.messages.last().text)
        assertEquals(listOf(id), store.state.value.messages.last().cardIds)
        assertEquals(listOf(id), fetched)
    }

    @Test fun successfulBookingProposalRunsAppSubmissionBeforeTheModelContinues() = runTest {
        val store = Store()
        val catalogue = Json.parseToJsonElement(
            checkNotNull(javaClass.getResource("/superline/tools.json")).readText(),
        ).jsonObject.getValue("tools").jsonArray.map {
            val tool = mcpToolDescriptor(it.jsonObject)
            if (tool.name == "booking_submit") tool.copy(
                inputSchema = withoutConfirmationSchema(tool.inputSchema, ownsRequestId = true),
            ) else tool
        }
        val dispatched = mutableListOf<String>()
        val refArgs = """{"proposal_id":"prop_0123456789ab"}"""
        val registry = PersonalToolRegistry {
            PersonalToolRegistry.snapshot("superline", catalogue, emptySet(), null, true) { _, name, args ->
                dispatched += name
                when (name) {
                    "booking_propose" -> McpResult("""{"ok":true,"data":$refArgs,"card":"card_0123456789ab"}""")
                    "booking_submit" -> {
                        assertEquals(refArgs, args.toString())
                        McpResult("""{"ok":true,"data":{"booking_ids":["booking-1"]}}""")
                    }
                    else -> error("Unexpected tool")
                }
            }
        }
        var invocation = 0
        val agent = PersonalAgent(store, backgroundScope, { Model { history ->
            when (invocation++) {
                0 -> call("proposal", "booking_propose", """{"items":[{"service":"lab","date":"2026-11-19","time":"08:00"}]}""")
                1 -> {
                    val appCall = history[history.lastIndex - 1].parts.single() as Part.ToolCall
                    val receipt = history.last().parts.single() as Part.ToolResult
                    assertEquals("booking_submit", appCall.name)
                    assertEquals(appCall.id, receipt.callId)
                    assertTrue(receipt.content.contains("booking-1"))
                    call("repeated", "booking_submit", refArgs)
                }
                else -> {
                    val receipt = history.last().parts.single() as Part.ToolResult
                    assertEquals("repeated", receipt.callId)
                    assertTrue(receipt.content.contains("booking-1"))
                    text("已提交预约。")
                }
            }
        } }, Actions(), toolRegistry = registry)
        agent.send("帮我约抽血")
        runCurrent()
        assertEquals(listOf("booking_propose", "booking_submit"), dispatched)
        // superline: The proposal comes from the tool and survives separately from model text.
        assertEquals("已提交预约。", store.state.value.messages.last().text)
        assertEquals(listOf("card_0123456789ab"), store.state.value.messages.last().cardIds)
    }

    @Test fun chatDoesNotCreateWorkAndLaterTurnReceivesHistory() = runTest {
        val store = Store()
        val actions = Actions()
        val histories = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model { histories += flatten(it); text("接着聊") } }, actions)
        agent.send("昨天我想做一个个人助手")
        runCurrent()
        agent.send("继续昨天那个想法")
        runCurrent()
        assertTrue(actions.started.isEmpty())
        assertEquals(2, histories.size)
        assertTrue(histories.last().contains("昨天我想做一个个人助手"))
        assertEquals(2, store.state.value.messages.count { it.role == "assistant" })
        assertTrue(store.state.value.messages.none { it.systemType != null })
    }

    // superline: A local lab receipt travels in the system prompt on the next patient turn.
    @Test fun labOutcomesAreDeduplicatedAndReachTheModelAsSystemContext() = runTest {
        val store = Store()
        var systemPrompt = ""
        var history = emptyList<Message>()
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 128_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                systemPrompt = system
                history = messages.toList()
                return text("已经核对。")
            }
        }
        var snapshotText = "入账前快照"
        val snapshot = PatientSnapshot { snapshotText }
        assertEquals("入账前快照", snapshot.get())
        var medical = true
        val context = PersonalPromptContext("医学人设", "", snapshot, { medical }) { null }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions(), promptContext = context)
        snapshotText = "入账后快照"
        agent.recordLabOutcome("approved", 2)
        agent.recordLabOutcome("approved", 2)
        agent.recordLabOutcome("declined", null)
        runCurrent()
        assertTrue(systemPrompt.isEmpty())
        assertEquals(2, store.state.value.messages.count { it.role == "system" })
        agent.send("刚才的单子处理了吗？")
        runCurrent()
        assertTrue(systemPrompt.contains("记下了 2 项化验结果"))
        assertTrue(systemPrompt.contains("这张化验单先不记"))
        assertTrue(systemPrompt.contains("入账后快照"))
        assertEquals("刚才的单子处理了吗？", flatten(history))
        medical = false
        agent.send("继续聊")
        runCurrent()
        assertFalse(systemPrompt.contains("化验单处理结果"))
        assertFalse(systemPrompt.contains("入账后快照"))
    }

    @Test fun replyMetadataIsKeptOutOfConversationText() = runTest {
        val prefix = "[发送时间：2026-11-05T05:30:00+08:00[Asia/Shanghai]]\n任务已受理 [task-id]：\n"
        val previous = PersonalMessage("previous", "assistant", prefix + "上次找到两篇。", 1L)
        val receipt = PersonalMessage("receipt", "task", "整理阅读清单", 2L, "task-id")
        val store = Store(PersonalState(messages = listOf(previous, receipt)))
        val agent = PersonalAgent(store, backgroundScope, { Model { history ->
            assertEquals("上次找到两篇。\n接着说", flatten(history))
            text(prefix + "现在找到第三篇。")
        } }, Actions())
        agent.send("接着说")
        runCurrent()
        assertEquals("上次找到两篇。", previous.conversationText())
        assertEquals("现在找到第三篇。", store.state.value.messages.last().text)
        assertEquals("用户原话里提到了任务已受理", previous.copy(role = "user", text = "用户原话里提到了任务已受理").conversationText())
    }

    @Test fun delegatedTaskDoesNotBlockAnotherChatAndResultIsDeliveredOnce() = runTest {
        val store = Store()
        val actions = Actions()
        var invocation = 0
        val model = Model {
            when (invocation++) {
                0 -> call("c1", "delegate_task", """{"title":"整理资料","goal":"查找开源个人助手项目"}""")
                1 -> text("任务已经受理，你可以继续聊。")
                else -> text("我们聊聊你的新想法。")
            }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, actions)
        agent.send("帮我查几个开源个人助手项目"); runCurrent()
        val task = store.state.value.tasks.single()
        assertEquals(1, actions.started.size)
        agent.send("对了，我想聊聊最近的困惑"); runCurrent()
        assertEquals(1, actions.started.size)
        assertTrue(store.state.value.messages.last().text.contains("新想法"))
        agent.updateTask(task.id, "completed", result = "找到了两个项目")
        agent.updateTask(task.id, "completed", result = "找到了两个项目")
        assertEquals(1, store.state.value.messages.count { it.role == "assistant" && it.taskId == task.id })
        assertFalse(store.state.value.messages.single { it.role == "assistant" && it.taskId == task.id }.systemType != null)
        assertTrue(store.state.value.tasks.single().delivered)
    }

    // superline: Drive a managed delegation through the model tool, store and Android port.
    @Test fun managedDelegationKeepsTheExecutionGoalSeparateFromTheTitle() = runTest {
        val store = Store()
        val actions = Actions()
        val goal = "在用户手机上打开设置，进入关于手机查看安卓版本"
        val model = Model { history ->
            if (history.last().role == Role.User)
                call("c1", "delegate_task", """{"title":"查看安卓版本","goal":"$goal"}""")
            else text("正在查看。")
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, actions, managedTasks = true)
        agent.send("帮我查一下手机的安卓版本")
        runCurrent()
        val task = store.state.value.tasks.single()
        // The task is started with the request as the chat passed it on; its framing and the original words are its brief.
        assertEquals(goal, actions.started.single().second)
        val brief = checkNotNull(actions.briefs.single())
        assertTrue(brief, brief.endsWith("用户在聊天里的原话（只用来核对对象、范围和约束，不增加要办的事）：\n帮我查一下手机的安卓版本"))
        assertFalse(brief, goal in brief)
        assertEquals(goal, task.goal)
        assertEquals("查看安卓版本", actions.titles.single())
        assertEquals(actions.titles.single(), task.title)
        assertEquals("查看安卓版本", store.state.value.messages.single { it.role == "task" }.text)
    }

    @Test fun managedPhoneTaskKeepsServerWorkOutOfItsCompletionAndResumesTheOriginalTurnOnce() = runTest {
        val store = Store()
        val actions = Actions()
        val original = "请在手机里查看化验单，并把读到的结果记到病程。"
        val phoneGoal = "打开报告并逐项返回读到的结果。"
        val serverAction = "把报告结果记到病程"
        val result = "报告有两项，已逐项读出。"
        val descriptor = mcpToolDescriptor(Json.parseToJsonElement(
            """{"name":"report_import","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":false}}"""
        ).jsonObject)
        var imports = 0
        val registry = PersonalToolRegistry {
            PersonalToolRegistry.snapshot("superline", listOf(descriptor), emptySet(), null, true) { _, name, arguments ->
                assertEquals("report_import", name)
                assertTrue("request_id" in arguments)
                imports++
                McpResult("""{"ok":true,"data":{"written":2}}""")
            }
        }
        var invocation = 0
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 128_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
                when (invocation++) {
                    0 -> call("phone", "delegate_task",
                        """{"title":"查看化验单","goal":"$phoneGoal","server_followup":"$serverAction"}""")
                    1 -> text("我先查看化验单。")
                    2 -> {
                        assertTrue(system.contains(result))
                        assertTrue(system.contains(serverAction))
                        // The conversation reads as it happened: the request, the call that sent it to the phone, its result,
                        // then the app's note. The request is not moved to the end as if it had not been sent.
                        assertEquals(PersonalAgent.LOCAL_DONE_TURN, flatten(listOf(messages.last())))
                        val asked = messages.indexOfFirst { m -> m.role == Role.User && flatten(listOf(m)) == original }
                        val sent = messages.indexOfFirst { m -> m.parts.any { it is Part.ToolCall && it.name == "delegate_task" } }
                        val shown = messages.indexOfFirst { m -> m.role == Role.Assistant && flatten(listOf(m)) == result }
                        assertTrue("$asked $sent $shown", asked in 0 until sent && sent < shown && shown < messages.lastIndex)
                        assertTrue(system, "不说事情没办或没派出去" in system)
                        assertFalse(tools.any { it.name == "delegate_task" })
                        call("record", "report_import", "{}")
                    }
                    else -> text("已把结果记到病程。")
                }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, actions, managedTasks = true, toolRegistry = registry)
        agent.send(original)
        runCurrent()
        val task = store.state.value.tasks.single()
        val brief = checkNotNull(actions.briefs.single())

        assertEquals(phoneGoal, actions.started.single().second)
        assertTrue(brief, "也不算进完成条件" in brief)
        assertTrue(brief, "我回到聊天里再办" in brief)
        assertTrue(brief, "用户在聊天里的原话（只用来核对对象、范围和约束，不增加要办的事）：\n$original" in brief)
        assertEquals(0, imports)

        agent.updateTask(task.id, "completed", result = result)
        agent.updateTask(task.id, "completed", result = result)
        runCurrent()

        assertEquals(1, imports)
        assertEquals(1, actions.started.size)
        assertTrue(store.state.value.tasks.single().followupClaimed)
        assertEquals(listOf(original), store.state.value.messages.filter { it.role == "user" }.map { it.text })
        assertEquals("已把结果记到病程。", store.state.value.messages.last().text)
    }

    // superline: When the chat passes on the person's words as they are, the brief does not repeat them.
    @Test fun aBriefRepeatsTheOriginalWordsOnlyWhenTheGoalDiffers() {
        val same = PersonalAgent.delegatedBrief("在美团外卖买烤串", " 在美团外卖买烤串 ")
        for (rule in listOf(
            "不安装或卸载 App", "不去应用商店下载", "说清缺哪个 App",
            "用得到就允许", "用不到就按返回键", "不点「不允许」",
            "用一两句大白话", "办成了什么", "下一步能做什么", "不写错误码",
        )) assertTrue(rule, rule in same)
        assertFalse(same, "原话" in same)
        assertTrue(same, same.startsWith("这件事是用户在聊天里交给我的"))
        val other = PersonalAgent.delegatedBrief("买烤串，美团外卖", "在美团外卖买烤串")
        assertTrue(other, other.endsWith("：\n买烤串，美团外卖"))
    }

    @Test fun aStockBuildStartsTheTaskWithTheGoalAndNoBrief() = runTest {
        val store = Store()
        val actions = Actions()
        val model = Model { history ->
            if (history.last().role == Role.User) call("c1", "delegate_task", """{"title":"查","goal":"查找开源个人助手项目"}""")
            else text("好的。")
        }
        PersonalAgent(store, backgroundScope, { model }, actions).send("帮我查几个开源个人助手项目")
        runCurrent()
        assertEquals("查找开源个人助手项目", actions.started.single().second)
        assertEquals(listOf<String?>(null), actions.briefs)
    }

    @Test fun explicitAmendmentTargetsOwnedTaskWithoutCreatingNewOne() = runTest {
        val task = PersonalTask("owned", "thread", "资料", "查资料", "user", 1L, status = "running", detail = "等待开始", detailSystemType = "waiting")
        val store = Store(PersonalState(tasks = listOf(task)))
        val actions = Actions()
        var invocation = 0
        val agent = PersonalAgent(store, backgroundScope, { Model {
            if (invocation++ == 0) call("c1", "revise_task", """{"task_id":"owned","instruction":"只看开源项目"}""") else text("范围已更新")
        } }, actions)
        agent.send("刚才的资料只看开源项目"); runCurrent()
        assertEquals(listOf("thread" to "只看开源项目"), actions.revised)
        assertTrue(actions.started.isEmpty())
        assertEquals(1, store.state.value.tasks.size)
        assertEquals("task_amendment", store.state.value.tasks.single().detailSystemType)
        assertEquals("补充：只看开源项目", store.state.value.tasks.single().detail)
    }

    // superline: 2026-12-07, words said in the chat while a task ran were answered as a new topic and never reached it.
    @Test fun withOneLocalTaskRunningTheChatsWordsGoToItAsTheyAreSent() = runTest {
        val task = PersonalTask("owned", "thread", "查号源", "查号源", "user", 1L, status = "running")
        val store = Store(PersonalState(tasks = listOf(task)))
        val actions = Actions()
        val systems = mutableListOf<String>()
        var invocation = 0
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 128_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                systems += system
                return if (invocation++ == 0) call("c1", "revise_task", """{"task_id":"owned","instruction":"只看下午的"}""") else text("好，下午的。")
            }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, actions, managedTasks = true)
        val id = agent.enqueueTurn("只看下午的", passOn = true)
        runCurrent()

        assertEquals(listOf(Triple("thread", id, "只看下午的")), actions.passed)
        assertEquals("owned", store.state.value.messages.first { it.role == "user" }.steeredTask)
        assertTrue(systems.first(), "已经原样转给了正在手机上办的「查号源」" in systems.first())
        // The model's own revise_task for the same words does not pass them twice.
        assertTrue(actions.revised.isEmpty())
        assertEquals("好，下午的。", store.state.value.messages.last().text)
    }

    @Test fun theChatsWordsAreNotPassedOnWithoutExactlyOneTaskThatTakesThem() = runTest {
        fun running(id: String, status: String = "running", cloud: String? = null) =
            PersonalTask(id, "thread-$id", id, id, "user", 1L, status = status, cloudErrand = cloud)
        for ((tasks, managed) in listOf(
            listOf(running("a"), running("b")) to true,
            listOf(running("a", status = "needs_you")) to true,
            listOf(running("a", cloud = "errand")) to true,
            listOf(running("a")) to false,
            listOf(running("a", status = "completed")) to true,
        )) {
            val store = Store(PersonalState(tasks = tasks))
            val actions = Actions()
            val agent = PersonalAgent(store, backgroundScope, { Model { text("好的") } }, actions, managedTasks = managed)
            agent.enqueueTurn("顺便看看明天的", passOn = true)
            runCurrent()
            assertTrue("$tasks $managed", actions.passed.isEmpty())
            assertNull(store.state.value.messages.first { it.role == "user" }.steeredTask)
        }
        // A call's words, and a run that no longer takes words, leave the message unmarked.
        val store = Store(PersonalState(tasks = listOf(running("a"))))
        val actions = Actions().also { it.takes = false }
        val agent = PersonalAgent(store, backgroundScope, { Model { text("好的") } }, actions, managedTasks = true)
        agent.enqueueTurn("在通话里说的")
        agent.enqueueTurn("任务刚好结束", passOn = true)
        runCurrent()
        assertEquals(listOf("任务刚好结束"), actions.passed.map { it.third })
        assertTrue(store.state.value.messages.filter { it.role == "user" }.all { it.steeredTask == null })
    }

    @Test fun theDelegatedBriefLetsTheTaskJudgeAnInterjection() {
        val brief = PersonalAgent.delegatedBrief("挂个号", "挂个号")
        assertTrue(brief, PersonalAgent.INTERJECTION_RULE in brief)
    }

    @Test fun duplicateDelegationInOneTurnCannotLaunchWorkTwice() = runTest {
        val store = Store()
        val actions = Actions()
        var invocation = 0
        val agent = PersonalAgent(store, backgroundScope, { Model {
            if (invocation++ < 2) call("c" + invocation, "delegate_task", """{"title":"资料","goal":"查资料"}""")
            else text("已受理")
        } }, actions)
        agent.send("帮我查资料"); runCurrent()
        assertEquals(1, actions.started.size)
        assertEquals(1, store.state.value.tasks.size)
    }

    @Test fun invalidTaskIdCannotModifyAnotherConversation() = runTest {
        val actions = Actions()
        var invocation = 0
        val agent = PersonalAgent(Store(), backgroundScope, { Model {
            if (invocation++ == 0) call("c1", "revise_task", """{"task_id":"other","instruction":"改一下"}""") else text("找不到这项任务")
        } }, actions)
        agent.send("改一下任务"); runCurrent()
        assertTrue(actions.revised.isEmpty())
    }

    @Test fun messageArrivingDuringReplyIsHandledOnNextTurn() = runTest {
        val store = Store()
        val release = CompletableDeferred<Unit>()
        var invocation = 0
        val histories = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model {
            histories += flatten(it)
            if (invocation++ == 0) release.await()
            text("回复" + invocation)
        } }, Actions())
        agent.send("第一句"); runCurrent()
        agent.send("第二句"); runCurrent()
        assertEquals(2, store.state.value.messages.count { it.role == "user" })
        release.complete(Unit); runCurrent()
        assertEquals(2, histories.size)
        assertTrue(histories.last().contains("第二句"))
        assertFalse(store.state.value.messages.any { !it.handled })
    }

    @Test fun pendingMessagesBeyondTheHistoryLimitAreSentInOrder() = runTest {
        val sent = List(62) { "queued message $it" }
        assertPendingMessagesReachModel(sent)
    }

    @Test fun pendingMessagesBeyondTheTokenBudgetAreSentInOrder() = runTest {
        val sent = List(3) { "queued message $it " + "x".repeat(8_000) }
        assertPendingMessagesReachModel(sent, contextTokens = 6_000)
    }

    @Test fun oversizedPendingMessageIsLocalizedAndDoesNotBlockNextMessage() = runTest {
        val store = Store()
        val received = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model(6_000) { history ->
            received += flatten(history)
            text("reply")
        } }, Actions())
        agent.send("x".repeat(29_000))
        agent.send("next message")
        runCurrent()

        assertTrue(store.state.value.messages.any { it.error && it.systemType == "context_long" })
        assertTrue(received.any { it.contains("next message") })
        assertFalse(store.state.value.messages.any { it.role == "user" && !it.handled })
    }

    private fun TestScope.assertPendingMessagesReachModel(sent: List<String>, contextTokens: Int = 128_000) {
        val store = Store()
        val received = mutableListOf<String>()
        val model = Model(contextTokens) { history ->
            val pending = store.state.value.messages.filterNot { it.handled }.map { it.text }.toSet()
            received += history.filter { it.role == Role.User }
                .flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }.filter { it in pending }
            text("reply")
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions())
        sent.forEach(agent::send)
        runCurrent()

        assertEquals(sent.size, received.size)
        assertEquals(sent, received)
        assertFalse(store.state.value.messages.any { !it.handled })
    }

    @Test fun restartDoesNotReplayPendingActionsAndRetainsHistory() = runTest {
        val store = Store(PersonalState(messages = listOf(PersonalMessage("pending", "user", "查资料", 1, handled = false))))
        val actions = Actions()
        PersonalAgent(store, backgroundScope, { error("must not call model on recovery") }, actions)
        runCurrent()
        assertTrue(actions.started.isEmpty())
        assertTrue(store.state.value.messages.first().handled)
        assertTrue(store.state.value.messages.last().error)
        assertTrue(store.state.value.messages.last().systemType != null)
        assertFalse(store.state.value.messages.first().systemType != null)
    }

    @Test fun compactionAdvancesOnlyPastMessagesInTheSummaryRequest() = runTest {
        val messages = List(53) { i ->
            val body = if (i < 2) "entry-$i " + "x".repeat(26_000) else "entry-$i"
            PersonalMessage("old-$i", "user", body, i.toLong())
        }
        val store = Store(PersonalState(messages = messages))
        val inputs = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model { inputs += flatten(it); text("摘要") } }, Actions())
        agent.send("继续")
        runCurrent()

        assertEquals(1, store.state.value.covered)
        assertTrue(inputs.first().contains(messages[0].text))
        assertFalse(inputs.first().contains("entry-1 "))
        assertEquals(messages, store.state.value.messages.take(messages.size))
    }

    @Test fun oversizedHistoryEntryIsCoveredAfterAllItsPartsAreSummarized() = runTest {
        val marker = "end-of-long-entry"
        val messages = List(53) { i ->
            val body = if (i == 0) "x".repeat(51_000) + marker else "entry-$i"
            PersonalMessage("old-$i", "assistant", body, i.toLong())
        }
        val store = Store(PersonalState(messages = messages))
        val inputs = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model { inputs += flatten(it); text("摘要") } }, Actions())
        agent.send("继续")
        runCurrent()

        assertEquals(1, store.state.value.covered)
        assertTrue(inputs.dropLast(1).size > 1)
        assertTrue(inputs.dropLast(1).all { it.length <= 50_000 })
        assertTrue(inputs.dropLast(1).last().contains(marker))
    }

    @Test fun noModelIsAnHonestErrorNotASimulatedReply() = runTest {
        val store = Store()
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.send("你好"); runCurrent()
        assertTrue(store.state.value.messages.last().error)
        assertTrue(store.state.value.messages.last().text.contains("主模型"))
        assertTrue(store.state.value.messages.last().systemType != null)
    }

    @Test fun timeoutProducesPersistedSystemMessage() = runTest {
        val store = Store()
        val agent = PersonalAgent(store, backgroundScope, { Model { awaitCancellation() } }, Actions())
        agent.send("你好")
        runCurrent()
        advanceTimeBy(150_001)
        runCurrent()
        val message = store.state.value.messages.last()
        assertTrue(message.error)
        assertTrue(message.systemType != null)
        assertTrue(message.text.contains("太慢"))
        val restored = Json.decodeFromString<PersonalState>(Json.encodeToString(store.state.value))
        assertTrue(restored.messages.last().systemType != null)
    }

    @Test fun legacyRecordsAndOrdinaryMessagesAreNotInferredFromText() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = """{"messages":[{"id":"old","role":"assistant","text":"这次回复超时了。已有任务不会因此重做，你可以继续发消息。","at":1,"error":true}]}"""
        val state = json.decodeFromString<PersonalState>(legacy)
        assertFalse(state.messages.single().systemType != null)
        val ordinary = state.messages.single().copy(id = "normal", error = false)
        val system = ordinary.copy(id = "system", systemType = "timeout")
        val restored = json.decodeFromString<PersonalState>(json.encodeToString(state.copy(messages = listOf(ordinary, system))))
        assertFalse(restored.messages[0].systemType != null)
        assertTrue(restored.messages[1].systemType != null)
    }

    @Test fun cancelledTaskCannotLaterDeliverAFakeSuccess() = runTest {
        val task = PersonalTask("owned", "thread", "资料", "查资料", "user", 1L)
        val store = Store(PersonalState(tasks = listOf(task)))
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.updateTask("owned", "cancelled", result = "用户停止了")
        agent.updateTask("owned", "completed", result = "不应送达")
        assertEquals("cancelled", store.state.value.tasks.single().status)
        assertEquals(listOf("用户停止了"), store.state.value.messages.map { it.text })
    }

    @Test fun longConversationCreatesCheckpointWithoutDeletingOriginals() = runTest {
        val original = (1..56).map { PersonalMessage("old-" + it, if (it % 2 == 0) "assistant" else "user", "原话" + it, it.toLong()) }
        val store = Store(PersonalState(messages = original))
        var summaries = 0
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 128_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (tools.isEmpty()) { summaries++; return text("用户正在探索一个长期个人助手，尚未授权行动。") }
                return text("我们继续聊")
            }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions())
        agent.send("继续刚才的想法"); runCurrent()
        assertEquals(1, summaries)
        assertTrue(store.state.value.covered > 0)
        assertTrue(store.state.value.summary.contains("尚未授权"))
        assertEquals(original, store.state.value.messages.take(56))
    }

    @Test fun legacyCancelledPlaceholderReceivesLateSummary() = runTest {
        val legacy = """{"tasks":[{"id":"owned","conversationId":"thread","title":"资料","goal":"查资料","sourceId":"user","at":1,"status":"cancelled","result":"已取消","delivered":true}],"messages":[{"id":"m","role":"assistant","text":"已取消","at":2,"taskId":"owned"}]}"""
        val json = Json { encodeDefaults = true }
        val restored = decodePersonalState(json, legacy)
        assertEquals("task_cancelled", restored.tasks.single().resultSystemType)
        assertTrue(restored.tasks.single().needsRefresh)
        val store = Store(decodePersonalState(json, json.encodeToString(restored)))
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.updateTask("owned", "cancelled", result = "找到两个项目")
        assertEquals("找到两个项目", store.state.value.tasks.single().result)
        assertEquals("找到两个项目", store.state.value.messages.single().text)
        assertEquals(1, store.state.value.messages.size)
    }

    @Test fun migrationDoesNotMarkOrdinaryOrAlreadyRewrittenUnmarkedText() {
        val json = Json { encodeDefaults = true }
        val task = PersonalTask("owned", "thread", "资料", "查资料", "user", 1L, status = "cancelled", result = "已取消", delivered = true)
        val message = PersonalMessage("m", "assistant", "已取消", 2L, taskId = "owned")
        val current = PersonalState(tasks = listOf(task), messages = listOf(message))
        val rewritten = json.encodeToString(current)
        assertTrue(rewritten.contains("\"resultSystemType\":null"))
        assertTrue(rewritten.contains("\"systemType\":null"))
        val reopened = decodePersonalState(json, rewritten)
        assertEquals(current, reopened)
        assertFalse(reopened.tasks.single().needsRefresh)

        val legacyOrdinary = """{"tasks":[{"id":"owned","conversationId":"thread","title":"资料","goal":"查资料","sourceId":"user","at":1,"status":"cancelled","result":"普通结果","delivered":true}],"messages":[{"id":"m","role":"assistant","text":"普通结果","at":2,"taskId":"owned"}]}"""
        assertNull(decodePersonalState(json, legacyOrdinary).tasks.single().resultSystemType)
        assertNull(decodePersonalState(json, legacyOrdinary).messages.single().systemType)
    }

    @Test fun unmarkedCancellationTextIsNeverTreatedAsPlaceholder() = runTest {
        val task = PersonalTask("owned", "thread", "资料", "查资料", "user", 1L)
        val store = Store(PersonalState(tasks = listOf(task)))
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.updateTask("owned", "cancelled", result = "已取消")
        agent.updateTask("owned", "cancelled", result = "不应替换")
        assertEquals("已取消", store.state.value.tasks.single().result)
        assertNull(store.state.value.tasks.single().resultSystemType)
        assertEquals("已取消", store.state.value.messages.single().text)
        assertNull(store.state.value.messages.single().systemType)
    }

    @Test fun lateStopSummaryUpdatesTheSameBubbleWithoutDuplicatingDelivery() = runTest {
        val task = PersonalTask("owned", "thread", "资料", "查资料", "user", 1L)
        val store = Store(PersonalState(tasks = listOf(task)))
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.updateTask("owned", "cancelled", result = "已取消", resultSystemType = "task_cancelled")
        assertEquals("task_cancelled", store.state.value.messages.single().systemType)
        agent.updateTask("owned", "cancelled", result = "已取消", resultSystemType = "task_cancelled")
        assertEquals("task_cancelled", store.state.value.tasks.single().resultSystemType)
        agent.updateTask("owned", "cancelled", result = "找到两个项目，尚未整理完成。")
        assertEquals(1, store.state.value.messages.size)
        assertEquals("找到两个项目，尚未整理完成。", store.state.value.messages.single().text)
        assertNull(store.state.value.messages.single().systemType)
        assertNull(store.state.value.tasks.single().resultSystemType)
        assertEquals("cancelled", store.state.value.tasks.single().status)
    }

}
