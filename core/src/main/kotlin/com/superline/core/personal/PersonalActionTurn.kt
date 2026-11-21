package com.superline.core.personal

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalStore
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Propagates the native idempotency key without adding model-controlled schema fields. */
internal class ActionDispatch(val requestId: String, val recordActualId: (String) -> Unit) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ActionDispatch>
}

internal class PersonalActionTurn(
    private val store: PersonalStore, private val owner: String?, private val current: () -> Boolean,
    private val patient: PersonalMessage, private val today: LocalDate?, private val tools: List<ToolSpec>,
    private val reads: ReadToolTurn?, private val memory: PersonalMemory?,
    private val choose: suspend (ActionIntent, ToolSpec, Boolean) -> ModelReply,
    private val local: suspend (Part.ToolCall, String?) -> Part.ToolResult,
    private val confirmationPending: () -> Boolean,
    private val onDispatch: () -> Unit,
    private val accept: (Part.ToolCall, Part.ToolResult) -> Unit,
) {
    private var repaired = false
    private var generations = 0

    suspend fun run(intent: ActionIntent): String {
        intent.clarification?.let { return it }
        if (intent.tool == "trial_match_start" && confirmationPending()) return "已有一项操作等待您确认。"
        if (intent.tool.startsWith("trial_match")) return resolveTrial(intent)
        return perform(intent)
    }

    private suspend fun resolveTrial(original: ActionIntent): String {
        if (!current() || tools.none { it.name == "trial_match_result" }) return "暂时查不到此前的核对状态。"
        val filter = original.args.wireString("trial_id")
        val query = Part.ToolCall("read_" + UUID.randomUUID(), "trial_match_result", original.args.toString())
        onDispatch()
        val result = reads?.call(query)
        val root = result?.takeUnless { it.isError }?.let { parseObject(it.text) }
        val data = root?.takeIf { it["ok"] == JsonPrimitive(true) }?.get("data") as? JsonObject
        val runs = data?.get("runs") as? JsonArray ?: return "暂时查不到此前的核对状态。"
        if (data["truncated"] == JsonPrimitive(true)) return "核对记录不完整，请告诉我试验登记号。"
        val records = runs.map { it as? JsonObject ?: return "暂时无法确认核对记录。" }
            .filter { filter == null || it.wireString("trial_id") == filter }
        val targets = records.map { it.wireString("trial_id") }.distinct()
        if (targets.size > 1) return "您想核对哪项试验？请告诉我登记号。"
        val target = filter ?: targets.singleOrNull() ?: return "您想核对哪项试验？请告诉我登记号。"
        val intent = original.copy(args = buildJsonObject { put("trial_id", target) })
        // Results are newest first. Any live run blocks another start.
        val active = records.firstOrNull { it.wireString("status") in setOf("queued", "running", "awaiting_confirmation") }
        val latest = active ?: records.firstOrNull()
        val receipt = latest?.let { ActionReplyPolicy.trial(it, target, it.wireString("status") == "awaiting_confirmation") }
        if (original.tool == "trial_match_result" || active != null || receipt != null && receipt.stage != "trial_failed") {
            return receipt?.let { ActionReplyPolicy.sentence(intent, it) } ?: "暂时查不到这项核对的进度。"
        }
        if (latest?.get("historical") == JsonPrimitive(true)) return "只有历史核对记录，请先核对当前试验和资料。"
        if (latest == null && (filter == null || "再试" in patient.text)) return "暂时查不到这项核对的失败记录。"
        return perform(intent, latest?.wireString("job_id"))
    }

    private suspend fun perform(intent: ActionIntent, previousJob: String? = null): String {
        val spec = tools.singleOrNull { it.name == intent.tool }
            ?: return "当前无法使用这项功能。"
        if (owner == null || !current()) return "当前无法确认这项功能的使用状态。"
        val call = if (intent.tool == "reminder_set") {
            Part.ToolCall("app_" + UUID.randomUUID(), intent.tool, intent.args.toString())
        } else {
            suspend fun select(repair: Boolean): Part.ToolCall? {
                if (++generations > 8) return null
                val reply = choose(intent, spec, repair)
                if (reply.stopReason == StopReason.MaxTokens) return null
                return reply.parts.filterIsInstance<Part.ToolCall>().singleOrNull()?.takeIf { intent.accepts(it) }
            }
            select(false) ?: if (repaired) null else {
                repaired = true
                select(true)
            }
        } ?: return ActionReplyPolicy.sentence(intent, ActionReceipt("missing"))
        val proposed = dispatch(intent, call, previousJob)
        if (intent.tool != "booking_propose" || proposed.stage != "proposed") return ActionReplyPolicy.sentence(intent, proposed)
        if (tools.none { it.name == "booking_submit" }) return ActionReplyPolicy.sentence(intent, proposed)
        val submit = intent.copy(tool = "booking_submit", args = buildJsonObject { put("proposal_id", proposed.ref) })
        val result = dispatch(submit, Part.ToolCall("app_" + UUID.randomUUID(), submit.tool, submit.args.toString()))
        return ActionReplyPolicy.sentence(submit, result)
    }

    private suspend fun dispatch(intent: ActionIntent, call: Part.ToolCall, previousJob: String? = null): ActionReceipt {
        if (!current()) return ActionReceipt("missing")
        return journalAction(store, checkNotNull(owner), intent, call) { op ->
            if (!current()) return@journalAction ActionReceipt("missing")
            onDispatch()
            when (intent.tool) {
                "remember" -> {
                    if (memory == null) {
                        val result = local(call, null)
                        ActionReceipt(if (result.isError) "Unavailable" else "Accepted")
                    } else {
                        val saved = memory.write(intent.args.wireString("text").orEmpty(), listOf(patient), op.requestId)
                        ActionReceipt(saved.stage.name, saved.ref)
                    }
                }
                "delegate_task" -> {
                    val result = local(call, op.taskId)
                    val id = parseObject(result.content)?.wireString("task_id")
                    val task = store.state.value.tasks.singleOrNull { it.id == id && it.sourceId == patient.id &&
                        it.goal == intent.args.wireString("goal") }
                    when {
                        task?.status == "failed" || result.isError -> ActionReceipt("failed")
                        task != null && task.status != "cancelled" -> ActionReceipt("handed_off", task.id)
                        else -> ActionReceipt("unknown")
                    }
                }
                else -> {
                    val result = reads?.call(call, PatientWriteTurn(patient.id, patient.text, today)) ?: return@journalAction ActionReceipt("missing")
                    val part = Part.ToolResult(call.id, result.text, result.isError)
                    val observed = ActionReplyPolicy.fromResult(intent, part)
                    // A broken submission can have committed. Look up only the same trial; never start again.
                    val fact = if (intent.tool == "trial_match_start" && observed.stage == "unknown" && current()) {
                        recoverTrial(intent, previousJob) ?: observed
                    } else observed
                    if (current()) accept(call, part)
                    fact
                }
            }
        }
    }

    private suspend fun recoverTrial(intent: ActionIntent, previousJob: String?): ActionReceipt? {
        val id = intent.args.wireString("trial_id") ?: return null
        val query = Part.ToolCall("read_" + UUID.randomUUID(), "trial_match_result", intent.args.toString())
        onDispatch()
        val result = reads?.call(query)?.takeUnless { it.isError } ?: return null
        val envelope = parseObject(result.text)?.takeIf { it["ok"] == JsonPrimitive(true) } ?: return null
        val data = envelope["data"] as? JsonObject ?: return null
        if (data["truncated"] == JsonPrimitive(true)) return null
        val latest = (data["runs"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        if (latest.wireString("job_id") == previousJob || latest["historical"] == JsonPrimitive(true)) return null
        return ActionReplyPolicy.trial(latest, id)
    }
}

/** Reserve a logical action atomically. Process loss or duplicate calls reuse only its recorded evidence. */
internal suspend fun journalAction(
    store: PersonalStore, owner: String, intent: ActionIntent, call: Part.ToolCall,
    send: suspend (PersonalOperation) -> ActionReceipt,
): ActionReceipt {
    val digest = MessageDigest.getInstance("SHA-256").digest(canonicalJson(intent.args).toString().toByteArray())
        .joinToString("") { "%02x".format(it) }
    val key = listOf(owner, intent.source, intent.index, intent.tool, digest).joinToString("\n")
    val request = if (intent.tool == "booking_submit") "confirm-" + intent.args.wireString("proposal_id")
        else "pw-" + UUID.nameUUIDFromBytes(key.toByteArray())
    val op = PersonalOperation(owner, intent.source, intent.index, intent.tool, digest, request, call.id,
        taskId = if (intent.tool == "delegate_task") UUID.randomUUID().toString() else null)
    var existing: PersonalOperation? = null
    store.update { s ->
        existing = s.operations.firstOrNull { it.owner == owner && it.source == intent.source &&
            it.index == intent.index && it.tool == intent.tool }
        if (existing == null) s.copy(operations = s.operations + op) else s
    }
    existing?.let { return if (it.fingerprint == digest) it.receipt else ActionReceipt("unknown") }
    fun update(change: (PersonalOperation) -> PersonalOperation) = store.update { s ->
        s.copy(operations = s.operations.map { if (it.source == op.source && it.index == op.index &&
            it.owner == owner && it.tool == op.tool) change(it) else it })
    }
    val receipt = try {
        withContext(ActionDispatch(request) { actual -> update { it.copy(requestId = actual) } }) { send(op) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ActionReceipt("unknown")
    }
    update { it.copy(receipt = receipt) }
    return receipt
}
