package com.wangzan101.mika.core.personal

import com.superline.core.mcp.ConfirmGrant
import com.superline.core.mcp.ConfirmKind
import com.superline.core.mcp.ConfirmOperation
import com.superline.core.mcp.ConfirmRun
import com.superline.core.mcp.GuardedMcpEndpoint
import com.superline.core.mcp.withManagedInvocation
import com.superline.core.personal.MemoryChange
import com.superline.core.personal.PersonalMemory
import com.superline.core.personal.PersonalPromptContext
import com.superline.core.personal.PersonalServerTime
import com.superline.core.personal.PersonalToolRegistry
import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.cap.mcp.McpEndpoint
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.cap.mcp.mcpToolDescriptor
import com.wangzan101.mika.core.model.*
import java.io.File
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

/**
 * R14: the personal agent runs Mika's native loop. Every turn offers the whole catalogue, the model decides, and its
 * text is published as written. Nothing in front of the model reads the sentence, and nothing behind it rewrites the reply.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PersonalNativeLoopTest {
    private class Store(initial: PersonalState = PersonalState(greetingShown = true)) : PersonalStore {
        override val state = MutableStateFlow(initial)
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private class Actions : PersonalActions {
        val started = mutableListOf<Triple<String, String, String>>()
        override fun start(conversationId: String, goal: String) { started += Triple(conversationId, goal, "") }
        override fun start(conversationId: String, goal: String, title: String) { started += Triple(conversationId, goal, title) }
        override fun revise(conversationId: String, instruction: String) = "补充已交给原任务。"
        override fun cancel(conversationId: String) = "已请求停止"
        override fun remember(text: String, quote: String) = "已保存：$text"
        override fun memory() = ""
    }

    private class Request(val system: String, val messages: List<Message>, val tools: List<ToolSpec>, val stream: (String) -> Unit) {
        val toolResult get() = messages.last().parts.filterIsInstance<Part.ToolResult>().singleOrNull()
    }

    /** A model that records what it was offered and answers from the script. */
    private class Script(val answer: suspend (Request) -> ModelReply) : StreamingChatModel {
        val requests = mutableListOf<Request>()
        override val capabilities = Capabilities(true, false, 128_000, false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
            completeStreaming(system, messages, tools) {}
        override suspend fun completeStreaming(
            system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
        ): ModelReply = Request(system, messages.toList(), tools, onText).also { requests += it }.let { answer(it) }
    }

    private class Memory(override var available: Boolean = true) : PersonalMemory {
        val forgotten = mutableListOf<Pair<String, String?>>()
        val updated = mutableListOf<List<String?>>()
        var change = MemoryChange("forgotten", text = "复诊陪同人是我哥哥", original = "我的复诊陪同人是我哥哥")
        override suspend fun open() = ""
        override suspend fun remember(text: String, users: List<PersonalMessage>) = "记下了：$text。"
        override suspend fun recall(query: String) = ""
        override suspend fun forget(text: String, requestId: String?): MemoryChange {
            forgotten += text to requestId
            return change
        }
        override suspend fun update(
            text: String, oldValue: String?, newValue: String, newText: String, source: String, requestId: String?,
        ): MemoryChange {
            updated += listOf(text, oldValue, newValue, newText, source, requestId)
            return change
        }
    }

    private fun text(value: String) = ModelReply(listOf(Part.Text(value)), StopReason.EndTurn, null)
    private fun call(name: String, args: String, said: String? = null) = ModelReply(
        listOfNotNull(said?.let { Part.Text(it) }, Part.ToolCall("call-$name", name, args)), StopReason.ToolUse, null)

    private val time = OffsetDateTime.parse("2026-11-24T09:00:00+08:00")
    private val context = PersonalPromptContext("你叫小茵。", "") { PersonalServerTime(time.toLocalDate(), "本轮服务端日期：2026-11-24", time) }
    private val catalogue = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/superline/tools.json")).readText(),
    ).jsonObject.getValue("tools").jsonArray.map { mcpToolDescriptor(it.jsonObject) }

    /** The managed server behind the same guard the app uses: protected submissions reach it only through [card]. */
    private class Hospital(
        private val descriptors: List<com.wangzan101.mika.core.cap.mcp.McpToolDescriptor>,
        private val card: suspend (ConfirmOperation) -> ConfirmGrant,
    ) {
        val received = mutableListOf<Pair<String, JsonObject>>()
        val shown = mutableListOf<ConfirmOperation>()
        private val raw = object : McpEndpoint {
            override val serverId = "superline"
            override fun tools() = descriptors
            override suspend fun call(name: String, arguments: JsonObject): McpResult {
                received += name to arguments
                return McpResult(when (name) {
                    "booking_propose" -> """{"ok":true,"server_time":"2026-11-24T09:00:00+08:00","today":"2026-11-24",
                        "data":{"proposal_id":"$PROPOSAL","status":"held"},"card":"card_0123456789ab"}"""
                    "booking_submit" -> """{"ok":true,"data":{"proposal_id":"$PROPOSAL","status":"submitted","booking_ids":["bk_1"]}}"""
                    "trial_match_start" -> """{"ok":true,"data":{"trial_id":"NCT06723665","status":"queued","job_id":"job_1"}}"""
                    else -> error("Unexpected tool $name")
                })
            }
        }
        private val guarded = GuardedMcpEndpoint(raw) { _, operation ->
            shown += operation
            card(operation)
        }
        val registry = PersonalToolRegistry {
            val run = ConfirmRun("personal-test", "personal-main")
            PersonalToolRegistry.snapshot("superline", guarded.tools(), PersonalAgent.TOOLS.map { it.name }.toSet(), null, true) { _, name, args ->
                withManagedInvocation(run, Origin.Model(0)) { guarded.call(name, args) }
            }
        }
    }

    private fun TestScope.managedAgent(
        store: Store, model: Script, actions: Actions = Actions(), memory: PersonalMemory? = Memory(),
        registry: PersonalToolRegistry? = PersonalToolRegistry {
            PersonalToolRegistry.snapshot("superline", catalogue, PersonalAgent.TOOLS.map { it.name }.toSet(), null, true) { _, name, _ ->
                error("Unexpected dispatch of $name")
            }
        },
    ) = PersonalAgent(store, backgroundScope, { model }, actions, promptContext = context, serverMemory = memory,
        toolRegistry = registry, managedTasks = true)

    private val ownerWordings = listOf("你帮我看看手机上有啥好玩的", "发吧", "9点", "重头开始吧")

    @Test fun everyWordingIsOfferedTheSameFullCatalogue() = runTest {
        val wordings = ownerWordings + listOf("我今天打过卡了吗？", "不要打开美团", "算了，先别约了", "如果以后要抽血，怎么约？",
            "记住我喜欢上午", "今天天气不错")
        val model = Script { text("好。") }
        val agent = managedAgent(Store(), model)
        for (words in wordings) {
            agent.send(words)
            runCurrent()
        }
        assertEquals(wordings.size, model.requests.size)
        val offered = model.requests.map { request -> request.tools.map { it.name } }
        assertEquals("the catalogue changed with the wording", 1, offered.distinct().size)
        val names = offered.first()
        // Mika's own tools, the memory tools of a patient whose memory is on, and every managed tool the registry returned.
        assertEquals(listOf("delegate_task", "revise_task", "cancel_task", "remember", "recall_history", "forget_memory", "update_memory"),
            names.take(7))
        val managed = PersonalToolRegistry.snapshot("superline", catalogue, PersonalAgent.TOOLS.map { it.name }.toSet(), null, true) { _, _, _ ->
            error("Unexpected dispatch")
        }.specs.map { it.name }
        assertEquals(managed, names.drop(7))
        assertTrue(names.containsAll(listOf("booking_propose", "checkin", "ledger_add", "reminder_set", "sched_constraints",
            "status_read", "trial_prescreen", "kb_guideline")))
        assertEquals(names.size, names.distinct().size)
        // No sentence-shaped instruction is added to the prompt either: every turn has the same instructions.
        assertEquals(1, model.requests.map { it.system }.distinct().size)
        assertTrue(model.requests.none { "这是询问已有信息" in it.system })
    }

    @Test fun stockChatOffersMikasFiveToolsForEveryWording() = runTest {
        val model = Script { text("好。") }
        val agent = PersonalAgent(Store(), backgroundScope, { model }, Actions())
        for (words in ownerWordings) {
            agent.send(words)
            runCurrent()
        }
        assertEquals(List(ownerWordings.size) { PersonalAgent.TOOLS.map { it.name } }, model.requests.map { r -> r.tools.map { it.name } })
        assertEquals(listOf("delegate_task", "revise_task", "cancel_task", "remember", "recall_history"), PersonalAgent.TOOLS.map { it.name })
    }

    @Test fun theModelsTextIsStoredExactlyAsWritten() = runTest {
        // Words the removed claim lexicon used to hold back or replace, said in a turn that called no tool.
        val replies = listOf("我查了一下，你上周四抽过血。", "约好了，周四早上八点，记得空腹。", "记下了，以后叫你老周。",
            "已经帮你设好提醒了，明早七点。", "系统显示周四上午还有号。", "我现在去查，稍等。", "好的。")
        for (managed in listOf(true, false)) {
            var next = 0
            val model = Script { text(replies[next++]) }
            val store = Store()
            val agent = if (managed) managedAgent(store, model) else PersonalAgent(store, backgroundScope, { model }, Actions())
            for (reply in replies) {
                agent.send("随便聊聊")
                runCurrent()
                val last = store.state.value.messages.last()
                assertEquals("assistant", last.role)
                assertEquals(reply, last.text)
                assertFalse(last.error)
                assertNull(last.systemType)
            }
            assertEquals(replies, store.state.value.messages.filter { it.role == "assistant" }.map { it.text })
        }
    }

    @Test fun textIsStreamedAsItArrivesWithoutBeingHeld() = runTest {
        val release = CompletableDeferred<Unit>()
        val model = Script { request ->
            request.stream("约好了")
            release.await()
            text("约好了，周四早上八点。")
        }
        val store = Store()
        val agent = managedAgent(store, model)
        agent.send("周四的抽血约上了吗")
        runCurrent()
        assertEquals("约好了", agent.preview.value)
        release.complete(Unit)
        runCurrent()
        assertEquals("约好了，周四早上八点。", store.state.value.messages.last().text)
        assertEquals("", agent.preview.value)
    }

    @Test fun aDelegateTaskCallCreatesAndStartsAPersonalTask() = runTest {
        val goal = "看看这台手机上装了哪些好玩的应用和游戏，挑几个说给用户听"
        val model = Script { request ->
            if (request.toolResult == null) call("delegate_task", """{"title":"看看手机上好玩的","goal":"$goal"}""")
            else text("好，我去手机上看看，有结果告诉你。")
        }
        val store = Store()
        val actions = Actions()
        val agent = managedAgent(store, model, actions)
        agent.send(ownerWordings.first())
        runCurrent()
        val task = store.state.value.tasks.single()
        assertEquals(goal, task.goal)
        assertEquals("看看手机上好玩的", task.title)
        assertEquals(store.state.value.messages.single { it.role == "user" }.id, task.sourceId)
        assertEquals(listOf(Triple(task.conversationId, goal, "看看手机上好玩的")), actions.started)
        // The chat follows the latest task that has not ended: its steps and small window are shown from this record.
        assertFalse(task.terminal)
        assertEquals(task, store.state.value.tasks.lastOrNull { !it.terminal })
        assertEquals(task.id, store.state.value.messages.single { it.role == "task" }.taskId)
        assertTrue(Json.parseToJsonElement(checkNotNull(model.requests.last().toolResult).content).jsonObject["task_id"] == JsonPrimitive(task.id))
        assertEquals("好，我去手机上看看，有结果告诉你。", store.state.value.messages.last().text)
    }

    @Test fun aSilentFinalStepEndsTheTurnWithWhatTheModelLastSaid() = runTest {
        var step = 0
        val model = Script {
            if (++step == 1) call("delegate_task", """{"title":"查资料","goal":"查找开源个人助手项目"}""", said = "好，我去查一下。")
            else text("")
        }
        val store = Store()
        val agent = managedAgent(store, model)
        agent.send("帮我查几个开源个人助手项目")
        runCurrent()
        assertEquals(1, store.state.value.tasks.size)
        val last = store.state.value.messages.last()
        assertEquals("好，我去查一下。", last.text)
        assertFalse(last.error)
    }

    @Test fun aBookingProposalRunsTheNativeConfirmationAndItsOutcomeIsFedBack() = runTest {
        val hospital = Hospital(catalogue) { ConfirmGrant.Approved(TOKEN) }
        var step = 0
        val model = Script {
            when (++step) {
                1 -> call("booking_propose", """{"items":[{"service":"lab","date":"2026-11-26","time":"08:00"}]}""")
                else -> text("周四早上八点的抽血约上了。")
            }
        }
        val store = Store()
        val agent = managedAgent(store, model, registry = hospital.registry)
        agent.send("9点")
        runCurrent()
        // The proposal went out with an app-owned request ID, the card was shown once, and the app submitted on consent.
        assertEquals(listOf("booking_propose", "booking_submit"), hospital.received.map { it.first })
        assertTrue(hospital.received[0].second.getValue("request_id").jsonPrimitive.content.matches(Regex("pw-[0-9a-f-]{36}")))
        assertEquals(ConfirmKind.Proposal to PROPOSAL, hospital.shown.single().let { it.kind to it.ref })
        val submitted = hospital.received[1].second
        assertEquals(setOf("proposal_id", "request_id", "confirm_token"), submitted.keys)
        assertEquals(JsonPrimitive(TOKEN), submitted["confirm_token"])
        // The model continued from the submission's result, as a tool result of the app's own call.
        val replay = model.requests.last().messages.takeLast(2)
        val appCall = replay[0].parts.filterIsInstance<Part.ToolCall>().single()
        val outcome = replay[1].parts.single() as Part.ToolResult
        assertEquals("booking_submit", appCall.name)
        assertEquals(appCall.id, outcome.callId)
        assertFalse(outcome.isError)
        assertTrue("bk_1" in outcome.content && TOKEN !in outcome.content)
        assertTrue(model.requests.none { request -> TOKEN in request.messages.toString() || TOKEN in request.system })
        val answer = store.state.value.messages.last()
        assertEquals("周四早上八点的抽血约上了。", answer.text)
        assertEquals(listOf("card_0123456789ab"), answer.cardIds)
        assertEquals(2, model.requests.size)
    }

    @Test fun aDeclinedCardSubmitsNothingAndTheModelIsToldSo() = runTest {
        val hospital = Hospital(catalogue) { ConfirmGrant.Declined }
        var step = 0
        val model = Script {
            when (++step) {
                1 -> call("booking_propose", """{"items":[{"service":"lab","date":"2026-11-26","time":"08:00"}]}""")
                else -> text("好，那先不约了，想换时间跟我说。")
            }
        }
        val store = Store()
        val agent = managedAgent(store, model, registry = hospital.registry)
        agent.send("发吧")
        runCurrent()
        assertEquals(1, hospital.shown.size)
        assertEquals(listOf("booking_propose"), hospital.received.map { it.first })
        val outcome = checkNotNull(model.requests.last().toolResult)
        assertTrue(outcome.isError)
        assertTrue("不同意" in outcome.content && "booking_cancelled" in outcome.content)
        assertEquals("好，那先不约了，想换时间跟我说。", store.state.value.messages.last().text)
    }

    @Test fun aProtectedCallByTheModelReachesTheServerOnlyThroughTheCard() = runTest {
        var decision: ConfirmGrant = ConfirmGrant.Declined
        val hospital = Hospital(catalogue) { decision }
        val model = Script { request ->
            if (request.toolResult == null) call("trial_match_start", """{"trial_id":"NCT06723665"}""") else text("知道了。")
        }
        val store = Store()
        val agent = managedAgent(store, model, registry = hospital.registry)
        agent.send("核对一下这个试验")
        runCurrent()
        assertEquals(1, hospital.shown.size)
        assertTrue(hospital.received.isEmpty())
        assertTrue(checkNotNull(model.requests.last().toolResult).isError)
        decision = ConfirmGrant.Approved(TOKEN)
        agent.send("还是核对吧")
        runCurrent()
        assertEquals(2, hospital.shown.size)
        assertEquals("trial_match_start", hospital.received.single().first)
        assertEquals(JsonPrimitive(TOKEN), hospital.received.single().second["confirm_token"])
        assertFalse(checkNotNull(model.requests.last().toolResult).isError)
    }

    @Test fun forgettingAndChangingAMemoryAreToolsBackedByTheMemoryService() = runTest {
        val memory = Memory()
        val earlier = PersonalMessage("old", "assistant", "记下了：复诊陪同人是我哥哥。", 1)
        val store = Store(PersonalState(greetingShown = true, messages = listOf(earlier), summary = "他提过复诊陪同人的事。别的照旧。"))
        var step = 0
        val model = Script {
            when (++step) {
                1 -> call("forget_memory", """{"text":"复诊陪同人"}""")
                2 -> text("好，这条不记了。")
                3 -> call("update_memory", """{"old":"复查偏好的时间","new":"复查偏好的时间是周三上午"}""")
                else -> text("改好了，现在记的是周三上午。")
            }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions(), serverMemory = memory, turnOwner = { "subject" })
        agent.send("别再记我哥陪我复诊这件事了")
        runCurrent()
        val (topic, requestId) = memory.forgotten.single()
        assertEquals("复诊陪同人", topic)
        assertTrue(checkNotNull(requestId).matches(Regex("pw-[0-9a-f-]{36}")))
        // The tool result is the service's own outcome, and the reply is the model's.
        val outcome = Json.parseToJsonElement(checkNotNull(model.requests[1].toolResult).content).jsonObject
        assertEquals(JsonPrimitive("forgotten"), outcome["status"])
        assertFalse("我哥哥" in outcome.toString())
        assertEquals("好，这条不记了。", store.state.value.messages.last().text)
        // The forgotten line no longer comes back from this device's transcript or summary, and the turn is not learning material.
        assertFalse("复诊陪同人是我哥哥" in store.state.value.messages.single { it.id == "old" }.text)
        assertFalse("复诊陪同人" in store.state.value.summary)
        assertTrue("别的照旧。" in store.state.value.summary)
        assertEquals("memory", store.state.value.turnOutbox.single().parts.first { it.role == "user" }.action)

        memory.change = MemoryChange("updated", text = "复查偏好的时间是周三上午", previous = "复查偏好的时间是周一下午")
        agent.send("复查改到周三上午吧")
        runCurrent()
        assertEquals(listOf("复查偏好的时间", null, "复查偏好的时间是周三上午", "复查偏好的时间是周三上午", "复查改到周三上午吧"),
            memory.updated.single().take(5))
        assertTrue(checkNotNull(memory.updated.single()[5]).startsWith("pw-"))
        val updated = Json.parseToJsonElement(checkNotNull(model.requests[3].toolResult).content).jsonObject
        assertEquals(JsonPrimitive("updated"), updated["status"])
        assertEquals(JsonPrimitive("复查偏好的时间是周三上午"), updated["text"])
        assertFalse("周一下午" in updated.toString())
        assertEquals("改好了，现在记的是周三上午。", store.state.value.messages.last().text)
    }

    @Test fun theMemoryToolsAreOfferedOnlyWhileServerMemoryIsOn() = runTest {
        val memory = Memory(available = false)
        val model = Script { request -> if (request.toolResult == null) call("forget_memory", """{"text":"称呼"}""") else text("现在改不了。") }
        val agent = PersonalAgent(Store(), backgroundScope, { model }, Actions(), serverMemory = memory)
        agent.send("把称呼忘掉")
        runCurrent()
        assertTrue(model.requests.all { request -> request.tools.none { it.name == "forget_memory" || it.name == "update_memory" } })
        assertTrue(model.requests.first().tools.any { it.name == "remember" })
        assertTrue(checkNotNull(model.requests.last().toolResult).isError)
        assertTrue(memory.forgotten.isEmpty())
        memory.available = true
        agent.send("把称呼忘掉")
        runCurrent()
        assertTrue(model.requests.last().tools.any { it.name == "forget_memory" })
        // Stock Mika has no server memory and never sees them.
        assertTrue(PersonalAgent.TOOLS.none { it.name == "forget_memory" || it.name == "update_memory" })
    }

    @Test fun stateWrittenByTheGateBuildStillLoads() = runTest {
        val r13 = """{"messages":[
            {"id":"u1","role":"user","text":"约周四抽血","at":1,"serverTime":"2026-11-24T09:00:00+08:00"},
            {"id":"a1","role":"assistant","text":"周四能约的时间有：08:00。","at":2,"cardIds":["card_0123456789ab"],
             "schedule":{"date":"2026-11-26","service":"lab","times":["08:00"],"services":["lab"]},
             "trialChoices":{"NCT06723665":"某试验"},"clarifiesMessage":"u1","clarifiesTool":"booking_propose",
             "stopQuestionTaskId":"t1","focusedTrial":"NCT06723665"}],
          "tasks":[{"id":"t1","conversationId":"c1","title":"查看网页","goal":"打开网页","sourceId":"u1","at":3,
             "status":"completed","result":"看完了","delivered":true}],
          "greetingShown":true,
          "operations":[{"owner":"P000043","source":"u1","index":0,"tool":"delegate_task","fingerprint":"ab","requestId":"pw-1",
             "callId":"c","receipt":{"stage":"handed_off","ref":"t1","availableTimes":[]},"taskId":"t1"}],
          "turnOutbox":[{"owner":"P000043","requestId":"turn-a1-2","parts":[
             {"role":"user","text":"约周四抽血","ts":"2026-11-24T09:00:00+08:00","action":"memory"}]}]}"""
        // The app's store reads with these settings (FilePersonalStore).
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val state = decodePersonalState(json, r13)
        assertEquals(listOf("u1", "a1"), state.messages.map { it.id })
        assertEquals(listOf("card_0123456789ab"), state.messages.last().cardIds)
        assertEquals("completed", state.tasks.single().status)
        assertEquals("memory", state.turnOutbox.single().parts.single().action)
        assertEquals(state, decodePersonalState(json, json.encodeToString(PersonalState.serializer(), state)))
        val store = Store(state)
        val model = Script { text("周四早上八点可以。") }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions())
        agent.send("就约八点")
        runCurrent()
        assertEquals("周四早上八点可以。", store.state.value.messages.last().text)
        assertTrue(model.requests.single().messages.any { m -> m.parts.any { it is Part.Text && "周四能约的时间有" in it.text } })
    }

    @Test fun theGatesFixedSentencesExistNowhereInTheApp() {
        val gone = listOf("我这边查不到记录", "这次没办新的事", "另外那件事我没办", "这是询问已有信息", "请直接回答已有信息")
        val roots = listOf(File("src/main"), File("../app/src/main"))
        for (root in roots) assertTrue("${root.path} not found (the working directory should be core/)", root.isDirectory)
        val files = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "xml", "md", "json") }.toList() }
        assertTrue("too few sources scanned: ${files.size}", files.size > 500)
        assertTrue(files.any { it.name == "PersonalAgent.kt" } && files.any { it.name == "PersonalRuntime.kt" })
        val found = files.flatMap { file ->
            val content = file.readText()
            gone.filter { it in content }.map { "${file.path}: $it" }
        }
        assertTrue(found.joinToString("\n"), found.isEmpty())
        // The gate's files are gone with them.
        for (name in listOf("ActionIntent", "ActionReplyPolicy", "ActionClassifier", "PersonalActionTurn", "ScheduleBinding",
            "MemoryCommands", "DailyCheckin", "TrialPrescreenAnswer", "Recognition")) {
            assertTrue(name, files.none { it.name == "$name.kt" })
        }
    }

    private companion object {
        const val PROPOSAL = "prop_0123456789ab"
        val TOKEN = "cfm_" + "Z".repeat(32)
    }
}
