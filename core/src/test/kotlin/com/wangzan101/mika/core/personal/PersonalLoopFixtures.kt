package com.wangzan101.mika.core.personal

import com.superline.core.mcp.ConfirmGrant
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
import com.wangzan101.mika.core.cap.mcp.McpToolDescriptor
import com.wangzan101.mika.core.cap.mcp.mcpToolDescriptor
import com.wangzan101.mika.core.model.*
import java.time.OffsetDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.*

/** Shared fakes for the personal agent's loop tests: a store, the Android port, a scripted model and the managed server. */
internal class LoopStore(initial: PersonalState = PersonalState(greetingShown = true)) : PersonalStore {
    override val state = MutableStateFlow(initial)
    override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
}

internal class LoopActions : PersonalActions {
    val started = mutableListOf<Triple<String, String, String>>()
    override fun start(conversationId: String, goal: String) { started += Triple(conversationId, goal, "") }
    override fun start(conversationId: String, goal: String, title: String) { started += Triple(conversationId, goal, title) }
    /** The chat's own notes for each started task, in the order of [started]; null where it gave none. */
    val briefs = mutableListOf<String?>()
    override fun start(conversationId: String, goal: String, title: String, brief: String?) {
        briefs += brief
        start(conversationId, goal, title)
    }
    override fun revise(conversationId: String, instruction: String) = "补充已交给原任务。"
    override fun cancel(conversationId: String) = "已请求停止"
    override fun remember(text: String, quote: String) = "已保存：$text"
    override fun memory() = ""
}

internal class LoopRequest(
    val system: String, val messages: List<Message>, val tools: List<ToolSpec>, val stream: (String) -> Unit,
    /** The tool choice the request forced, or null for the model's own choice. */
    val toolChoice: String? = null,
) {
    val toolResult get() = messages.last().parts.filterIsInstance<Part.ToolResult>().singleOrNull()
    val calls get() = messages.flatMap { it.parts }.filterIsInstance<Part.ToolCall>()
    val texts get() = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
}

/** A model that records what it was offered and answers from the script. */
internal open class Script(contextTokens: Int = 128_000, val answer: suspend (LoopRequest) -> ModelReply) : StreamingChatModel {
    val requests = mutableListOf<LoopRequest>()
    override val capabilities = Capabilities(true, false, contextTokens, false)
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
        completeStreaming(system, messages, tools) {}
    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply = LoopRequest(system, messages.toList(), tools, onText).also { requests += it }.let { answer(it) }
    override suspend fun completeWithRequiredTool(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        LoopRequest(system, messages.toList(), tools, {}, toolChoice = "required").also { requests += it }.let { answer(it) }
}

internal class LoopMemory(override var available: Boolean = true) : PersonalMemory {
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

internal fun text(value: String) = ModelReply(listOf(Part.Text(value)), StopReason.EndTurn, null)
internal fun call(name: String, args: String, said: String? = null) = ModelReply(
    listOfNotNull(said?.let { Part.Text(it) }, Part.ToolCall("call-$name", name, args)), StopReason.ToolUse, null)

internal object LoopFixtures {
    const val PROPOSAL = "prop_0123456789ab"
    val TOKEN = "cfm_" + "Z".repeat(32)
    private val time = OffsetDateTime.parse("2026-11-24T09:00:00+08:00")
    val context = PersonalPromptContext("你叫 SuperLine。", "") { PersonalServerTime(time.toLocalDate(), "本轮服务端日期：2026-11-24", time) }
    val catalogue = Json.parseToJsonElement(
        checkNotNull(LoopFixtures::class.java.getResource("/superline/tools.json")).readText(),
    ).jsonObject.getValue("tools").jsonArray.map { mcpToolDescriptor(it.jsonObject) }
    val localNames = PersonalAgent.TOOLS.map { it.name }.toSet()

    /** A state as the gate build (r13) wrote it: no replay marker, and fields that no longer exist. [pending] is appended to its messages. */
    fun r13(pending: String = "") = """{"messages":[
        {"id":"u1","role":"user","text":"约周四抽血","at":1,"serverTime":"2026-11-24T09:00:00+08:00"},
        {"id":"a1","role":"assistant","text":"周四能约的时间有：08:00。","at":2,"cardIds":["card_0123456789ab"],
         "schedule":{"date":"2026-11-26","service":"lab","times":["08:00"],"services":["lab"]},
         "trialChoices":{"NCT06723665":"某试验"},"clarifiesMessage":"u1","clarifiesTool":"booking_propose",
         "stopQuestionTaskId":"t1","focusedTrial":"NCT06723665"}$pending],
      "tasks":[{"id":"t1","conversationId":"c1","title":"查看网页","goal":"打开网页","sourceId":"u1","at":3,
         "status":"completed","result":"看完了","delivered":true}],
      "greetingShown":true,
      "operations":[{"owner":"P000043","source":"u1","index":0,"tool":"delegate_task","fingerprint":"ab","requestId":"pw-1",
         "callId":"c","receipt":{"stage":"handed_off","ref":"t1","availableTimes":[]},"taskId":"t1"}],
      "turnOutbox":[{"owner":"P000043","requestId":"turn-a1-2","parts":[
         {"role":"user","text":"约周四抽血","ts":"2026-11-24T09:00:00+08:00","action":"memory"}]}]}"""
    val R13 = r13()
    /** How the app's store reads and writes (FilePersonalStore). */
    val storeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** The managed catalogue with no server behind it: any dispatch fails the test. */
    val offeredOnly = PersonalToolRegistry {
        PersonalToolRegistry.snapshot("superline", catalogue, localNames, null, true) { _, name, _ -> error("Unexpected dispatch of $name") }
    }
}

/** The managed server behind the same guard the app uses: protected submissions reach it only through [card]. */
internal class Hospital(
    private val descriptors: List<McpToolDescriptor> = LoopFixtures.catalogue,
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
                    "data":{"proposal_id":"${LoopFixtures.PROPOSAL}","status":"held"},"card":"card_0123456789ab"}"""
                "booking_submit" -> """{"ok":true,"data":{"proposal_id":"${LoopFixtures.PROPOSAL}","status":"submitted","booking_ids":["bk_1"]}}"""
                "trial_match_start" -> """{"ok":true,"data":{"trial_id":"NCT06723665","status":"queued","job_id":"job_1"}}"""
                "reminder_set" -> """{"ok":true,"data":{"id":"rem_1","at":"2026-11-25T07:00:00+08:00","text":"空腹抽血"}}"""
                "status_read" -> """{"ok":true,"server_time":"2026-11-24T09:00:00+08:00","today":"2026-11-24",
                    "as_of":"2026-11-24T09:00:00+08:00","data":{"next_injection":"2026-12-01","notes":"${"长".repeat(3000)}"}}"""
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
        PersonalToolRegistry.snapshot("superline", guarded.tools(), LoopFixtures.localNames, null, true) { _, name, args ->
            withManagedInvocation(run, Origin.Model(0)) { guarded.call(name, args) }
        }
    }
}

/** The superline chat as the app builds it: persona and server time, server memory, the managed catalogue. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.managedAgent(
    store: LoopStore, model: ChatModel, actions: LoopActions = LoopActions(), memory: PersonalMemory? = LoopMemory(),
    registry: PersonalToolRegistry? = LoopFixtures.offeredOnly, turnOwner: () -> String? = { null }, log: (String) -> Unit = {},
    actCheck: Boolean = false,
) = PersonalAgent(store, backgroundScope, { model }, actions, promptContext = LoopFixtures.context, serverMemory = memory,
    toolRegistry = registry, managedTasks = true, turnOwner = turnOwner, logTiming = log, actCheck = actCheck)
