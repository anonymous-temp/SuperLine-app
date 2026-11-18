package com.superline.core.personal

import com.superline.core.cards.CardReference
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.cap.mcp.McpToolDescriptor
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.ToolSpec
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.*

fun interface PersonalToolRegistry {
    suspend fun snapshot(): ReadToolTurn

    companion object {
        private val readNames = setOf(
            "ledger_query", "ledger_timeline", "scale_due", "status_read", "forecast", "baseline",
            "peers_compare", "symptom_triage", "sched_constraints", "sched_rollout", "mem_open",
            "mem_recall", "mem_list", "news_search", "news_for_me", "trial_prescreen", "trial_match_result",
            "kb_literature", "kb_guideline", "kb_label", "kb_insurance", "today",
        )
        private val reservedArguments = setOf(
            "patient", "patient_id", "token", "confirm_token", "request_id", "authorization", "url", "api_key",
        )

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
                serverId == "superline" && name in readNames && name !in localNames &&
                    (allowedTools == null || name in allowedTools) && (memoryEnabled || !name.startsWith("mem_")) &&
                    descriptor.annotations.let {
                        it.readOnlyHint == true && it.destructiveHint != true && it.openWorldHint != true &&
                            it.superlineConfirm == null && !it.malformedRisk
                    } && descriptor.inputSchema.text("type") == "object" &&
                    (descriptor.inputSchema["properties"] as? JsonObject).orEmpty().keys.none { it in reservedArguments }
            }
            return ReadToolTurn(tools.map { ToolSpec(it.name, it.description, it.inputSchema.toString()) }) { call ->
                val descriptor = tools.firstOrNull { it.name == call.name } ?: return@ReadToolTurn unavailableRead()
                val args = runCatching { Json.parseToJsonElement(call.argsJson) as? JsonObject }.getOrNull()
                    ?: return@ReadToolTurn unavailableRead()
                val properties = (descriptor.inputSchema["properties"] as? JsonObject).orEmpty()
                if (args.keys.any { it !in properties && it != "reason" }) return@ReadToolTurn unavailableRead()
                val clean = JsonObject(args - "reason" + ("reason" to JsonPrimitive("小茵查询本轮所需资料")))
                parseReadResult(execute(serverId, descriptor.name, clean))
            }
        }
    }
}

class ReadToolTurn internal constructor(
    val specs: List<ToolSpec>,
    private val execute: suspend (Part.ToolCall) -> McpResult,
) {
    suspend fun call(call: Part.ToolCall) = execute(call)
}

private const val RESULT_LIMIT = 3500

fun unavailableRead() = McpResult("""{"error":"现在取不到查询结果，请稍后再试。"}""", isError = true)

private fun parseReadResult(result: McpResult): McpResult {
    val envelope = runCatching { Json.parseToJsonElement(result.text) as? JsonObject }.getOrNull()
        ?: return unavailableRead()
    val ok = envelope.flag("ok") ?: return unavailableRead()
    val time = envelope.time("server_time") ?: return unavailableRead()
    if (envelope.text("today") != time.toLocalDate().toString() || result.isError == ok) return unavailableRead()
    val base = envelope.filterKeys { it in setOf("ok", "server_time", "today", "as_of", "data", "say", "card", "warnings", "error") }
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
    limited["data"] = JsonObject(data)
    for ((key, value) in (envelope["data"] as? JsonObject).orEmpty()) {
        if (key == "truncated") continue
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
