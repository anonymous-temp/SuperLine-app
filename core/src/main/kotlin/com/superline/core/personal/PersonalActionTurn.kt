package com.superline.core.personal

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalStore
import com.wangzan101.mika.core.shell.A11yObservation
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Propagates the native idempotency key without adding model-controlled schema fields. */
internal class ActionDispatch(val requestId: String, val forcedTrial: String?, val recordActualId: (String) -> Unit) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ActionDispatch>
}

internal class PersonalActionTurn(
    private val store: PersonalStore, private val owner: String?, private val current: () -> Boolean,
    private val patient: PersonalMessage, private val today: LocalDate?, private val tools: List<ToolSpec>,
    private val priorSchedule: ScheduleEvidence?,
    private val reads: ReadToolTurn?, private val memory: PersonalMemory?,
    private val phoneAccessibility: () -> StateFlow<A11yObservation>?,
    private val choose: suspend (ActionIntent, ToolSpec, Boolean) -> ModelReply,
    private val local: suspend (Part.ToolCall, String?) -> Part.ToolResult,
    private val priorTrialReply: suspend () -> PersonalMessage?,
    private val confirmationPending: () -> Boolean,
    private val onDispatch: () -> Unit,
    private val accept: (Part.ToolCall, Part.ToolResult) -> Unit,
) {
    var trialReferences: Map<String, String> = emptyMap()
        private set
    var focusedTrial: String? = null
        private set
    private var repaired = false
    private var generations = 0

    suspend fun run(intent: ActionIntent): String {
        intent.clarification?.let { return it }
        if (intent.tool == "trial_match_start" && confirmationPending()) return "还有一张确认卡等你点。"
        if (intent.tool.startsWith("trial_match")) return resolveTrial(intent)
        if (intent.tool == "ledger_query") {
            val date = recordQueryDate(intent.words, today) ?: return "要查哪天的打卡记录？"
            val result = readEnvelope("ledger_query", buildJsonObject {
                put("since", date.toString())
                put("limit", 50)
            })
            return DailyCheckin.readAnswer(date, result?.get("data") as? JsonObject)
        }
        if (intent.tool in MemoryCommands.tools) return changeMemory(intent)
        if (intent.tool == "cancel_task") {
            val target = intent.args.wireString("task_id")
            val tasks = store.state.value.tasks.filter { !it.terminal && (target == null || target == it.id) }
            if (target != null && tasks.isEmpty()) return "刚才那件事已经不在办了。"
            val task = tasks.singleOrNull() ?: return if (tasks.isEmpty()) "手机上现在没有在办的事。"
                else "有几件事在办，要停哪件，就在那件的卡片上点停止。"
            return perform(intent.copy(args = buildJsonObject { put("task_id", task.id) }))
        }
        if (intent.tool == "delegate_task" && requiresPhoneAccess(intent.args.wireString("goal").orEmpty())) {
            val service = phoneAccessibility()
            val initial = service?.value
            if (service != null && initial?.enabled == true && !initial.connected &&
                withTimeoutOrNull(5_000L) { service.first { it.connected } } == null) {
                return "手机正在重新连上，过一会儿再说一次。"
            }
        }
        return perform(intent)
    }

    /** Forget or change one remembered line. Only the memory service's receipt can say it was done. */
    private suspend fun changeMemory(intent: ActionIntent): String {
        if (owner == null || !current()) return "现在说不准这个能不能用。"
        val call = Part.ToolCall("app_" + UUID.randomUUID(), intent.tool, intent.args.toString())
        val receipt = journalAction(store, owner, intent, call) { op ->
            if (!current()) return@journalAction ActionReceipt("missing")
            val service = memory ?: return@journalAction ActionReceipt("memory_disabled")
            onDispatch()
            val args = intent.args
            val change = if (intent.tool == MemoryCommands.FORGET) service.forget(args.wireString("text").orEmpty(), op.requestId)
            else service.update(args.wireString("text").orEmpty(), args.wireString("old_value"),
                args.wireString("new_value").orEmpty(), args.wireString("new_text").orEmpty(),
                args.wireString("source_text").orEmpty(), op.requestId)
            if (current() && change.stage in setOf("forgotten", "updated")) stopRepeating(change, args.wireString("text"))
            ActionReceipt("memory_" + change.stage, detail = (change.text?.let { listOf(it) } ?: change.candidates)
                .joinToString("；").take(400).takeIf { it.isNotEmpty() })
        }
        return ActionReplyPolicy.sentence(intent, receipt)
    }

    /** What was just forgotten or replaced must not come back from this device's own transcript or summary. */
    private suspend fun stopRepeating(change: MemoryChange, topic: String?) {
        val gone = if (change.stage == "updated") change.previous else change.text
        val phrases = listOfNotNull(gone, change.original).map(String::trim).filter { it.length >= 4 }.distinct()
        if (phrases.isEmpty() && topic == null) return
        fun redact(text: String, withTopic: Boolean): String {
            var out = text
            for (phrase in phrases) out = out.replace(phrase, REDACTED)
            if (withTopic && topic != null && topic.length >= 3) {
                out = out.split(Regex("(?<=[。！？!?；;\\n])")).joinToString("") { sentence ->
                    if (topic in sentence) REDACTED_SENTENCE else sentence
                }
            }
            return out
        }
        store.update { s ->
            s.copy(
                messages = s.messages.map { m -> if (m.id == patient.id || phrases.none { it in m.text }) m else m.copy(text = redact(m.text, false)) },
                summary = redact(s.summary, true),
                // A turn still waiting to be delivered must not teach the platform the forgotten line again.
                turnOutbox = s.turnOutbox.mapNotNull { turn ->
                    val kept = turn.parts.filter { part -> phrases.none { it in part.text } }
                    if (kept.size == turn.parts.size) turn else if (kept.none { it.role == "user" }) null else turn.copy(parts = kept)
                },
            )
        }
    }

    private suspend fun readEnvelope(name: String, args: JsonObject = JsonObject(emptyMap())): JsonObject? {
        if (!current() || tools.none { it.name == name }) return null
        onDispatch()
        val result = reads?.call(Part.ToolCall("read_" + UUID.randomUUID(), name, args.toString()))
        val root = result?.takeUnless { it.isError }?.let { parseObject(it.text) }
        return root?.takeIf { current() && it["ok"] == JsonPrimitive(true) && it["data"] is JsonObject }
    }

    private suspend fun resolveTrial(original: ActionIntent): String {
        val previous = priorTrialReply()
        val screenedBefore = previous?.trialChoices.orEmpty()
        val priorTrials = previous?.displayedTrials()?.ifEmpty { screenedBefore }.orEmpty()
        val explicit = PatientActions.trialId.findAll(original.words).map { it.value }.toSet()
        val focus = previous?.focusedTrial?.takeIf { it in priorTrials && !PatientActions.hasOrdinal(original.words) &&
            (PatientActions.repeatTrial(original.words) || original.force || original.tool == "trial_match_result") }
        val ref = explicit.singleOrNull() ?: PatientActions.trialSelection(original.words, priorTrials).keys.singleOrNull() ?: focus
        // A recalled recommendation may carry only prose. Use its ID as a lookup key, never as proof.
        val mentioned = previous?.takeIf { priorTrials.isEmpty() && explicit.isEmpty() }?.let {
            PatientActions.trialId.findAll(it.text).map { match -> match.value }.distinct().singleOrNull()
        }
        val query = buildJsonObject { (ref ?: mentioned)?.let { put("trial_id", it) } }
        if (original.tool == "trial_match_result") {
            val spec = tools.singleOrNull { it.name == original.tool } ?: return "现在查不到核对进度。"
            // Request the named reader, then pin its reference even if the model answers with prose.
            try { choose(original.copy(args = query), spec, false) } catch (_: ModelError) { }
        }
        val resultEnvelope = readEnvelope("trial_match_result", query)
        val data = resultEnvelope?.get("data") as? JsonObject
        val records = (data?.get("runs") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val known = records.mapNotNull { it.wireString("trial_id") }.toSet()
        val lookedUp = data?.get("trial") as? JsonObject
        val verifiedMention = mentioned?.takeIf { it == lookedUp?.wireString("trial_id") || it in known }
        val retryOnly = PatientActions.repeatTrial(original.words) || original.force
        val reviewedChoices = priorTrials.keys.intersect(known)
        if (original.tool == "trial_match_result" || retryOnly) {
            if ((original.tool == "trial_match_result" || priorTrials.isEmpty() && explicit.isEmpty()) &&
                data?.completeTrialRuns() != true)
                return "核对记录还不全，现在查不到。"
            if (retryOnly && known.isEmpty() && priorTrials.isEmpty() && explicit.isEmpty() && verifiedMention == null)
                return "没找到你要重试的是哪个试验，告诉我名称或登记号。"
            if (retryOnly && known.size > 1 && explicit.isEmpty() && original.words == "再试一次")
                return "之前核对过好几个，重试哪个？告诉我登记号。"
            if (known.size > 1 && ref == null && explicit.isEmpty() && reviewedChoices.size != 1) return "核对哪个试验？告诉我登记号就行。"
            if (original.tool == "trial_match_result") {
                val target = ref ?: verifiedMention ?: reviewedChoices.singleOrNull() ?: known.singleOrNull()
                    ?: return "这个核对的进度现在查不到。"
                val row = records.firstOrNull { it.wireString("trial_id") == target }
                if (row == null) return "这个核对的进度现在查不到。"
                focusedTrial = target
                trialReferences = mapOf(target to row.wireString("title").orEmpty())
                val receipt = ActionReplyPolicy.trial(row, target, row.wireString("status") == "awaiting_confirmation")
                val status = ActionReplyPolicy.sentence(original, receipt)
                if (receipt.stage != "trial_done") return status
                val result = row["result"] as? JsonObject
                val summary = row.wireString("result_summary") ?: row.wireString("summary") ?: result?.wireString("summary")
                    ?: when (row.wireString("verdict") ?: result?.wireString("verdict")) {
                        "eligible", "met" -> "可能符合"
                        "ineligible", "not_met" -> "不符合"
                        "uncertain", "unknown" -> "待确认"
                        else -> null
                    }
                return status + (summary?.let { "结果是${it.take(300).trimEnd('。')}。" } ?: "")
            }
        }
        val preferred = when {
            explicit.isNotEmpty() -> explicit
            verifiedMention != null -> setOf(verifiedMention)
            retryOnly && ref == null && data?.completeTrialRuns() == true &&
                reviewedChoices.size == 1 -> reviewedChoices
            priorTrials.isNotEmpty() -> priorTrials.keys
            retryOnly -> known
            else -> emptySet()
        }
        // When the previous recommendation used only a title, retrieve IDs and titles together.
        val candidates = if (preferred.isNotEmpty()) {
            preferred.associateWith { id -> priorTrials[id] ?: lookedUp?.takeIf { it.wireString("trial_id") == id }?.wireString("title_zh").orEmpty() }
        } else {
            val screened = (readEnvelope("trial_prescreen")?.get("data") as? JsonObject)?.let(::trialChoices).orEmpty()
            val verified = screened.ifEmpty { known.associateWith { "" } }
            previous?.displayedTrials(verified).orEmpty()
        }
        trialReferences = candidates
        val selection = PatientActions.trialSelection(original.words, candidates).let { matched ->
            if (focus != null && matched.size > 1 && focus in matched) matched.filterKeys { it == focus } else matched
        }
        // A model guess can never disambiguate several rows. Keep the list for the user's follow-up.
        val target = selection.keys.singleOrNull()
        val latest = records.firstOrNull { it.wireString("trial_id") == target }
        val active = records.firstOrNull { it.wireString("trial_id") == target &&
            it.wireString("status") in setOf("queued", "running", "awaiting_confirmation") }
        if (target != null && active != null) {
            focusedTrial = target
            val stage = ActionReplyPolicy.trial(active, target, active.wireString("status") == "awaiting_confirmation")
            if (retryOnly && stage.stage in setOf("trial_queued", "trial_running")) {
                val elapsed = runCatching {
                    val start = OffsetDateTime.parse(active.wireString("started_at"))
                    val observed = OffsetDateTime.parse(resultEnvelope?.wireString("server_time"))
                    Duration.between(start, observed).takeUnless { it.isNegative }?.toMinutes()
                }.getOrNull()
                val duration = when (elapsed) {
                    null -> ""
                    0L -> "（刚开始）"
                    else -> "（已 ${elapsed} 分钟）"
                }
                return "还在核对$duration，出了结果想重来再跟我说。"
            }
            return ActionReplyPolicy.sentence(original, stage)
        }
        if (retryOnly && tools.any { it.name == "trial_match_result" } && data?.completeTrialRuns() != true)
            return "核对记录还不全，现在查不到。"
        val intent = original.copy(trialCandidates = selection.takeIf { target != null }.orEmpty())
        return perform(intent, latest?.wireString("job_id"), canRecover = data?.completeTrialRuns() == true)
    }

    private suspend fun perform(intent: ActionIntent, previousJob: String? = null, canRecover: Boolean = false): String {
        val spec = tools.singleOrNull { it.name == intent.tool }
            ?: return "这个现在用不了。"
        if (owner == null || !current()) return "现在说不准这个能不能用。"
        val booking = intent.tool == "booking_propose"
        val date = if (booking) ScheduleBinding.date(intent.words, today, priorSchedule) else null
        val time = if (booking) PatientActions.explicitTime(intent.words) else null
        val services = if (booking) ScheduleBinding.services(intent.words, priorSchedule) else emptySet()
        // FX6C: Without the server date no day can be bound. Asking the model would only confirm a guessed date, and the
        // answer to that question could not be booked either, so say so instead.
        if (booking && date == null && today == null) return ActionReplyPolicy.dateUnavailable(ScheduleBinding.dayWord(intent.words))
        var periodFallback = false
        val availableProposal = if (booking && date != null && time == null && services.isNotEmpty() &&
            ScheduleBinding.flexibleTime(intent.words, services)) {
            val query = buildJsonObject {
                put("date", date.toString())
                putJsonArray("services") { services.forEach { add(it) } }
            }
            val data = readEnvelope("sched_constraints", query)?.get("data") as? JsonObject
                ?: return "${ActionReplyPolicy.dayText(date.toString(), today?.toString())} 能约的时间现在查不到。"
            // Super-Line: No free slot in the requested half-day. Propose its first regular slot so the hospital's
            // receipt states the reason and the nearest bookable times, instead of asking or guessing.
            ScheduleBinding.availableProposal(data, date, services, intent.words)
                ?: services.singleOrNull()?.let { service ->
                    ScheduleBinding.periodStart(data, service, intent.words)?.let { start ->
                        periodFallback = true
                        buildJsonObject { putJsonArray("items") { add(buildJsonObject {
                            put("service", service); put("date", date.toString()); put("time", start)
                        }) } }
                    }
                }
                ?: return "${ScheduleBinding.dayWord(intent.words) ?: date}" +
                    (data.wireString("closed_reason")?.let { "：" + com.superline.core.mcp.safeConfirmationText(it).trimEnd('。') } ?: "没有号") + "，想换哪天？"
        } else null
        val contextual = intent.tool in setOf("booking_propose", "trial_match_start")
        val needsQuestion = when (intent.tool) {
            "booking_propose" -> availableProposal == null && (date == null || time == null || services.isEmpty())
            "trial_match_start" -> intent.trialCandidates.isEmpty()
            else -> false
        }
        val offered = if (needsQuestion) clarificationChoice(spec) else spec
        var question: String? = null
        suspend fun select(repair: Boolean): Part.ToolCall? {
            if (++generations > 8) return null
            val reply = choose(intent, offered, repair)
            if (reply.stopReason == StopReason.MaxTokens) return null
            val calls = reply.parts.filterIsInstance<Part.ToolCall>()
            val candidate = calls.singleOrNull()?.takeIf { it.name == spec.name }
            if (needsQuestion) {
                val args = candidate?.let { parseObject(it.argsJson) }
                val words = if (calls.isEmpty()) reply.parts.filterIsInstance<Part.Text>().singleOrNull()?.text
                    else args?.takeIf { it.keys == setOf("clarification") }?.wireString("clarification")
                question = words?.trim()?.takeIf { it.length in 2..160 && (it.endsWith("？") || it.endsWith("?")) &&
                    ActionReplyPolicy.safeTitle(it).isNotBlank() }
            }
            if (needsQuestion || candidate == null) return null
            // Some compatible providers include a display reason alongside the selected business fields.
            val args = parseObject(candidate.argsJson) ?: return null
            val businessCall = if (contextual && args.wireString("reason") != null)
                candidate.copy(argsJson = JsonObject(args - "reason").toString()) else candidate
            // Force is app-owned even if a provider echoes it despite the restricted schema.
            if (intent.tool == "trial_match_start") {
                val target = args.wireString("trial_id")
                if (target !in intent.trialCandidates || args.keys.any { it !in setOf("trial_id", "force", "reason") }) return null
                return candidate.copy(argsJson = buildJsonObject { put("trial_id", target) }.toString())
            }
            val boundCall = if (booking) {
                val proposed = parseObject(businessCall.argsJson) ?: return null
                val bound = ScheduleBinding.bookingArgs(proposed, date ?: return null, time ?: return null, services) ?: return null
                businessCall.copy(argsJson = bound.toString())
            } else businessCall
            return boundCall.takeIf(intent::accepts)
        }
        val direct = when {
            availableProposal != null -> availableProposal
            !intent.classified && intent.tool in setOf("reminder_set", "cancel_task", "checkin") -> intent.args
            intent.tool == "delegate_task" && PatientActions.directTask(intent.args.wireString("goal").orEmpty()) -> JsonObject(intent.args +
                ("title" to JsonPrimitive(intent.args.wireString("goal").orEmpty().let {
                    if (PatientActions.browserTask(it) || PatientActions.webLookup(it)) "查看网页" else "手机操作" })))
            else -> null
        }
        val selected = if (direct != null) {
            Part.ToolCall("app_" + UUID.randomUUID(), intent.tool, direct.toString())
        } else select(false) ?: if (question != null || repaired) null else {
            repaired = true
            select(true)
        }
        question?.let { return it }
        if (selected == null && needsQuestion && intent.tool == "trial_match_start")
            return "核对哪个试验？告诉我名称或登记号。"
        if (selected == null && needsQuestion && booking) return "想约哪天几点、约什么？"
        if (selected == null) return ActionReplyPolicy.sentence(intent, ActionReceipt("missing"))
        // Force belongs to the patient's explicit instruction, never to model-generated parameters.
        val call = if (intent.tool == "trial_match_start" && (intent.force || PatientActions.forceTrial(intent.words))) {
            selected.copy(argsJson = JsonObject(checkNotNull(parseObject(selected.argsJson)) + ("force" to JsonPrimitive(true))).toString())
        } else selected
        val bound = if (contextual) intent.copy(args = checkNotNull(parseObject(call.argsJson))) else intent
        val target = bound.args.wireString("trial_id")
        if (target != null) focusedTrial = target
        val dispatched = dispatch(bound, call, previousJob, canRecover)
        // The first slot stood for the whole half-day: "full" means the half-day is full, not that one time.
        val proposed = if (periodFallback && dispatched.stage == "failed" && dispatched.detail?.contains("约满") == true)
            dispatched.copy(detail = "${ScheduleBinding.dayWord(intent.words) ?: date}${ScheduleBinding.periodWord(intent.words).orEmpty()}的号约满了")
        else dispatched
        if (intent.tool != "booking_propose" || proposed.stage != "proposed") return ActionReplyPolicy.sentence(bound, proposed)
        if (tools.none { it.name == "booking_submit" }) return ActionReplyPolicy.sentence(bound, proposed)
        val submit = intent.copy(tool = "booking_submit", args = buildJsonObject { put("proposal_id", proposed.ref) })
        val result = dispatch(submit, Part.ToolCall("app_" + UUID.randomUUID(), submit.tool, submit.args.toString()))
        return ActionReplyPolicy.sentence(submit, result)
    }

    private suspend fun dispatch(intent: ActionIntent, call: Part.ToolCall, previousJob: String? = null, canRecover: Boolean = false): ActionReceipt {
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
                "cancel_task" -> {
                    val id = intent.args.wireString("task_id")
                    val result = local(call, null)
                    val task = store.state.value.tasks.singleOrNull { it.id == id }
                    when {
                        task?.status == "cancelled" -> ActionReceipt("stopped", id)
                        result.isError || task == null || task.terminal -> ActionReceipt("unknown")
                        else -> ActionReceipt("stop_requested", id)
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
                    val observed = ActionReplyPolicy.fromResult(intent, part, patient.serverTime)
                    // A broken submission can have committed. Look up only the same trial; never start again.
                    val fact = if (canRecover && intent.tool == "trial_match_start" && observed.stage == "unknown" && current()) {
                        recoverTrial(intent, previousJob) ?: observed
                    } else observed
                    if (current() && fact.stage != "trial_current") accept(call, part)
                    fact
                }
            }
        }
    }

    private suspend fun recoverTrial(intent: ActionIntent, previousJob: String?): ActionReceipt? {
        val id = intent.args.wireString("trial_id") ?: return null
        val query = Part.ToolCall("read_" + UUID.randomUUID(), "trial_match_result", buildJsonObject { put("trial_id", id) }.toString())
        onDispatch()
        val result = reads?.call(query)?.takeUnless { it.isError } ?: return null
        val envelope = parseObject(result.text)?.takeIf { it["ok"] == JsonPrimitive(true) } ?: return null
        val data = envelope["data"] as? JsonObject ?: return null
        if (!data.completeTrialRuns()) return null
        val latest = (data["runs"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        if (latest.wireString("job_id") == previousJob || latest["historical"] == JsonPrimitive(true)) return null
        return ActionReplyPolicy.trial(latest, id)
    }
}

/** The clarification alternative exists only on the model-facing schema. It is never dispatched. */
private fun clarificationChoice(spec: ToolSpec): ToolSpec {
    val properties = buildJsonObject {
        putJsonObject("clarification") {
            put("type", "string")
            put("description", "缺少预约时段或无法确定所指试验时，只填一句口语追问，用“你”，比如“想约哪天几点？”。")
        }
    }
    val shape = buildJsonObject {
        put("type", "object")
        put("properties", properties)
        put("additionalProperties", false)
        putJsonArray("required") { add("clarification") }
    }
    return spec.copy(parametersJsonSchema = shape.toString())
}

/** Compact candidate references survive size limits on long prescreen descriptions. */
internal fun trialChoices(data: JsonObject): Map<String, String> = buildMap {
    val rows = (data["trials"] ?: data["candidates"]) as? JsonArray ?: return@buildMap
    for (row in rows.filterIsInstance<JsonObject>()) {
        val id = row.wireString("trial_id") ?: continue
        if (com.superline.core.mcp.ConfirmKind.Trial.refPattern.matches(id)) {
            put(id, (row.wireString("title_zh") ?: row.wireString("title")).orEmpty().take(120))
        }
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
        val forcedTrial = intent.args.wireString("trial_id")?.takeIf { intent.tool == "trial_match_start" && intent.force }
        withContext(ActionDispatch(request, forcedTrial) { actual -> update { it.copy(requestId = actual) } }) { send(op) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ActionReceipt("unknown")
    }
    update { it.copy(receipt = receipt) }
    return receipt
}

private const val REDACTED = "（已忘掉的内容）"
private const val REDACTED_SENTENCE = "（这一条已忘掉。）"
