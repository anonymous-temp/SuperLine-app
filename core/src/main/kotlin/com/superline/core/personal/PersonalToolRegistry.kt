package com.superline.core.personal

import com.superline.core.cards.CardReference
import com.superline.core.mcp.ConfirmKind
import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.cap.mcp.McpToolDescriptor
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.ToolSpec
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.serialization.json.*

fun interface PersonalToolRegistry {
    suspend fun snapshot(): ReadToolTurn

    companion object {
        private val readNames = setOf(
            "patient_snapshot", "health_overview", "ledger_query", "ledger_timeline", "scale_due", "status_read", "forecast", "baseline",
            "peers_compare", "symptom_triage", "sched_constraints", "sched_rollout", "mem_open",
            "mem_recall", "mem_list", "news_search", "news_for_me", "trial_prescreen", "trial_match_result",
            "kb_literature", "kb_guideline", "kb_label", "kb_insurance", "today",
        )
        // Super-Line: Patient record writes run in the conversation. Each call gets one request ID, so a
        // retry in the same patient turn reuses the same write identifier.
        private val writeNames = setOf(
            "checkin", "scale_submit", "ledger_add", "ledger_correct", "booking_propose", "reminder_set", "news_feedback",
        )
        // Submissions still reach the server only through the native confirmation card.
        private val confirmNames = setOf("booking_submit", "trial_match_start")
        private val reservedArguments = setOf(
            "patient", "patient_id", "token", "confirm_token", "request_id", "authorization", "url", "api_key",
        )

        fun writes(name: String) = name in writeNames || name in confirmNames
        fun confirmed(name: String) = name in confirmNames

        fun snapshot(
            serverId: String,
            descriptors: List<McpToolDescriptor>,
            localNames: Set<String>,
            allowedTools: Set<String>?,
            memoryEnabled: Boolean,
            execute: suspend (String, String, JsonObject) -> McpResult,
        ): ReadToolTurn {
            val unique = descriptors.groupBy { it.name }.values.mapNotNull { it.singleOrNull() }
            val tools = unique.filter { descriptor ->
                val name = descriptor.name
                val annotations = descriptor.annotations
                val allowed = when (name) {
                    in readNames -> annotations.readOnlyHint == true && annotations.destructiveHint != true &&
                        annotations.openWorldHint != true && annotations.superlineConfirm == null
                    in writeNames -> annotations.readOnlyHint == false && annotations.destructiveHint != true &&
                        annotations.openWorldHint != true && annotations.superlineConfirm == null
                    in confirmNames -> annotations.superlineConfirm == true && annotations.readOnlyHint != true
                    else -> false
                }
                serverId == "superline" && allowed && !annotations.malformedRisk && name !in localNames &&
                    (allowedTools == null || name in allowedTools) && (memoryEnabled || !name.startsWith("mem_")) &&
                    descriptor.inputSchema.text("type") == "object" &&
                    modelProperties(descriptor).keys.none { it in reservedArguments }
            }
            var recordNeedsClarification = false
            return ReadToolTurn(tools.map { ToolSpec(it.name, it.description, modelSchema(it).toString()) },
                tools.filter { writes(it.name) }.mapTo(mutableSetOf()) { it.name }) { call, patient ->
                val descriptor = tools.firstOrNull { it.name == call.name } ?: return@ReadToolTurn unavailableRead()
                val args = runCatching { Json.parseToJsonElement(call.argsJson) as? JsonObject }.getOrNull()
                    ?: return@ReadToolTurn unavailableRead()
                val properties = modelProperties(descriptor)
                val name = descriptor.name
                if (name == "trial_match_start" && "force" in args) {
                    val trial = args.wireString("trial_id") ?: return@ReadToolTurn unavailableRead()
                    val classified = kotlin.coroutines.coroutineContext[ActionDispatch]?.forcedTrial == trial
                    val explicit = patient != null && PatientActions.parse(patient.messageId, patient.words, patient.today).any {
                        it.tool == name && PatientActions.forceTrial(it.words)
                    }
                    if (patient == null || args["force"] != JsonPrimitive(true) || !(classified || explicit))
                        return@ReadToolTurn unavailableRead()
                }
                if (args.keys.any { it !in properties && it != "reason" && !(name in patientRecordTools && it == "source_text") }) {
                    return@ReadToolTurn unavailableRead()
                }
                if (!writes(name)) {
                    val clean = JsonObject(args - "reason" + ("reason" to JsonPrimitive("小茵查询本轮所需资料")))
                    return@ReadToolTurn parseReadResult(execute(serverId, name, clean), name)
                }
                // The confirmation gate supplies the request ID of a protected submission itself.
                if (confirmed(name)) return@ReadToolTurn parseWriteResult(execute(serverId, name, args), name)
                if (patient == null) return@ReadToolTurn unavailableRead()
                val verified = if (name in patientRecordTools) {
                    if (recordNeedsClarification) return@ReadToolTurn clarificationRequired()
                    bindPatientRecord(name, args, patient) ?: run {
                        recordNeedsClarification = true
                        return@ReadToolTurn clarificationRequired()
                    }
                } else args
                val business = canonicalJson(if (name == "ledger_correct") verified else JsonObject(verified - "reason")) as JsonObject
                val identity = JsonArray(listOf(JsonPrimitive(patient.messageId), JsonPrimitive(name), business))
                val requestId = kotlin.coroutines.coroutineContext[ActionDispatch]?.requestId ?: ("pw-" + UUID.nameUUIDFromBytes(identity.toString().toByteArray(Charsets.UTF_8)))
                val noted = if (name == "ledger_correct") business
                    else JsonObject(business + ("reason" to JsonPrimitive("小茵按本人本轮的话办理")))
                val clean = JsonObject(noted + ("request_id" to JsonPrimitive(requestId)))
                parseWriteResult(execute(serverId, name, clean), name)
            }
        }
    }
}

class ReadToolTurn internal constructor(
    val specs: List<ToolSpec>,
    /** Model-facing names whose call changes his records or submits something. */
    val writes: Set<String>,
    private val execute: suspend (Part.ToolCall, PatientWriteTurn?) -> McpResult,
) {
    suspend fun call(call: Part.ToolCall, patient: PatientWriteTurn? = null) = execute(call, patient)

    /** Core-facing overload: the personal agent passes plain result fields and never sees the MCP capability types. */
    fun bookingSubmission(call: Part.ToolCall, content: String, isError: Boolean): Part.ToolCall? =
        bookingSubmission(call, McpResult(content, isError))

    fun bookingSubmission(call: Part.ToolCall, result: McpResult): Part.ToolCall? {
        if (call.name != "booking_propose" || result.isError) return null
        val envelope = parseObject(result.text)?.takeIf { it.flag("ok") == true } ?: return null
        val ref = (envelope["data"] as? JsonObject)?.wireString("proposal_id")
            ?.takeIf(ConfirmKind.Proposal.refPattern::matches) ?: return null
        return Part.ToolCall("app_" + UUID.randomUUID().toString().replace("-", ""), "booking_submit",
            buildJsonObject { put("proposal_id", ref) }.toString())
    }
}

internal fun canonicalJson(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonicalJson(it.value) })
    is JsonArray -> JsonArray(value.map(::canonicalJson))
    is JsonPrimitive -> value
}

/** The schema the model sees: the request ID of a write belongs to the app, never to the model. */
private fun modelSchema(descriptor: McpToolDescriptor): JsonObject {
    val schema = descriptor.inputSchema
    if (!PersonalToolRegistry.writes(descriptor.name)) return schema
    return JsonObject(schema + buildMap {
        put("properties", if (descriptor.name == "trial_match_start") JsonObject(modelProperties(descriptor) - "force") else modelProperties(descriptor))
        (schema["required"] as? JsonArray)?.let { required ->
            put("required", JsonArray(required.filterNot { (it as? JsonPrimitive)?.content in ownedArguments(descriptor) }))
        }
    })
}

private fun modelProperties(descriptor: McpToolDescriptor): JsonObject {
    val properties = descriptor.inputSchema["properties"] as? JsonObject ?: JsonObject(emptyMap())
    return if (PersonalToolRegistry.writes(descriptor.name)) JsonObject(properties - ownedArguments(descriptor)) else properties
}

private fun ownedArguments(descriptor: McpToolDescriptor) =
    if (descriptor.name in patientRecordTools) setOf("request_id", "source_text") else setOf("request_id")

/** Keep the receipt the model needs. A refused or unconfirmed submission arrives as plain text. */
private fun parseWriteResult(result: McpResult, name: String): McpResult {
    val envelope = result.structuredContent ?: parseObject(result.text)
    val ok = envelope?.flag("ok")
    if (ok == true && result.isError) return unavailableRead()
    if (envelope == null || ok == null) {
        val message = result.text.takeIf { it.isNotBlank() && result.isError }?.take(300) ?: "现在办不了，请稍后再试。"
        return McpResult(buildJsonObject {
            put("ok", false)
            putJsonObject("error") { put("code", "not_done"); put("message", message) }
        }.toString(), isError = true)
    }
    val kept = envelope.filterKeys {
        it in setOf("ok", "server_time", "today", "as_of", "data", "say", "card", "cards", "warnings", "error", "duplicate")
    }.toMutableMap()
    if (kept["card"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let(CardReference::valid) } != true) {
        kept.remove("card")
    }
    var text = JsonObject(kept).toString()
    if (text.length > RESULT_LIMIT && name == "trial_match_start" && ok) {
        (kept["data"] as? JsonObject)?.let { kept["data"] = trialSummary(it) }
        kept.remove("say")
        text = JsonObject(kept).toString()
    }
    if (text.length > RESULT_LIMIT) {
        val data = (kept["data"] as? JsonObject).orEmpty()
        val limited = mutableMapOf<String, JsonElement>("truncated" to JsonPrimitive(true))
        kept["data"] = JsonObject(limited)
        for ((key, value) in data) {
            limited[key] = value
            kept["data"] = JsonObject(limited)
            if (JsonObject(kept).toString().length > RESULT_LIMIT) limited.remove(key)
        }
        kept["data"] = JsonObject(limited)
        text = JsonObject(kept).toString()
    }
    return McpResult(text, isError = !ok)
}

private fun trialSummary(row: JsonObject): JsonObject = buildJsonObject {
    for (key in listOf("trial_id", "job_id", "status", "already", "historical", "verdict", "started_at", "completed_at", "finished_at", "truncated")) {
        row[key]?.let { put(key, it) }
    }
    for (key in listOf("summary", "result_summary")) row.wireString(key)?.let { put(key, it.take(300)) }
    if ("verdict" !in row) (row["result"] as? JsonObject)?.wireString("verdict")?.let { put("verdict", it) }
}

internal fun JsonObject.completeTrialRuns() = this["runs"] is JsonArray &&
    (this["truncated"] != JsonPrimitive(true) || this["runs_complete"] == JsonPrimitive(true))

private const val RESULT_LIMIT = 3500

fun unavailableRead() = McpResult("""{"error":"现在取不到查询结果，请稍后再试。"}""", isError = true)

private fun parseReadResult(result: McpResult, name: String): McpResult {
    val envelope = result.structuredContent ?: parseObject(result.text)
        ?: return unavailableRead()
    val ok = envelope.flag("ok") ?: return unavailableRead()
    val time = envelope.time("server_time") ?: return unavailableRead()
    if (envelope.text("today") != time.toLocalDate().toString() || result.isError == ok) return unavailableRead()
    val base = envelope.filterKeys { it in setOf("ok", "server_time", "today", "as_of", "data", "say", "card", "cards", "warnings", "error") }
    if ("as_of" in envelope && envelope.time("as_of") == null) return unavailableRead()
    if (!ok) {
        val error = envelope["error"] as? JsonObject ?: return unavailableRead()
        val code = error.text("code")?.takeIf { it.matches(Regex("[a-z_]{1,40}")) } ?: return unavailableRead()
        val message = error.text("message")?.take(500) ?: return unavailableRead()
        if ("retry" in error && error.flag("retry") == null) return unavailableRead()
        return McpResult(buildJsonObject {
            put("ok", false)
            put("server_time", envelope.getValue("server_time"))
            put("today", envelope.getValue("today"))
            putJsonObject("error") {
                put("code", code)
                put("message", message)
                error.flag("retry")?.let { put("retry", it) }
            }
        }.toString(), isError = true)
    }
    if ("data" !in envelope || "error" in envelope ||
        ("say" in envelope && envelope.text("say") == null) ||
        ("card" in envelope && envelope.text("card")?.let(CardReference::valid) != true) ||
        ("warnings" in envelope && (envelope["warnings"] as? JsonArray)?.all { it is JsonPrimitive && it.isString } != true)
    ) return unavailableRead()
    if ("as_of" !in envelope && containsNumber(envelope.getValue("data"))) return unavailableRead()
    val full = JsonObject(base).toString()
    if (full.length <= RESULT_LIMIT) return McpResult(full)
    val limited = base.filterKeys { it !in setOf("data", "warnings", "say") }.toMutableMap()
    val data = mutableMapOf<String, JsonElement>("truncated" to JsonPrimitive(true))
    if (name == "trial_match_result") {
        val original = envelope["data"] as? JsonObject
        val runs = original?.get("runs") as? JsonArray
        if (runs != null && original["truncated"] != JsonPrimitive(true) && runs.all { it is JsonObject }) {
            val compact = JsonArray(runs.map { trialSummary(it.jsonObject) })
            val projection = JsonObject(limited + ("data" to buildJsonObject {
                put("truncated", true)
                put("runs_complete", true)
                put("runs", compact)
                val trial = original["trial"] as? JsonObject
                trial?.wireString("trial_id")?.let { id ->
                    putJsonObject("trial") {
                        put("trial_id", id)
                        trial.wireString("title_zh")?.let { put("title_zh", it.take(120)) }
                    }
                }
            }))
            if (projection.toString().length <= RESULT_LIMIT) return McpResult(projection.toString())
        }
    }
    if (name == "trial_prescreen") {
        val choices = (envelope["data"] as? JsonObject)?.let(::trialChoices).orEmpty()
        data["candidates"] = buildJsonArray {
            choices.entries.take(10).forEach { (id, title) ->
                add(buildJsonObject { put("trial_id", id); put("title", title) })
            }
        }
    }
    limited["data"] = JsonObject(data)
    for ((key, value) in (envelope["data"] as? JsonObject).orEmpty()) {
        if (key in data) continue
        data[key] = value
        if (JsonObject(limited).toString().length > RESULT_LIMIT) data.remove(key)
    }
    return McpResult(JsonObject(limited).toString())
}

private fun containsNumber(value: JsonElement): Boolean = when (value) {
    is JsonObject -> value.values.any(::containsNumber)
    is JsonArray -> value.any(::containsNumber)
    is JsonPrimitive -> !value.isString && value.doubleOrNull != null
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun JsonObject.time(key: String) = text(key)?.let { value ->
    runCatching { OffsetDateTime.parse(value) }.getOrNull()?.takeIf { it.offset == ZoneOffset.ofHours(8) }
}
