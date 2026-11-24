package com.superline.core.personal

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.core.personal.PersonalTask
import com.wangzan101.mika.core.personal.PersonalToolRecord
import kotlinx.serialization.json.*

/**
 * The compact record of a tool call that stays on its turn and is replayed to the model in later turns, so the
 * history shows what was done and not only what was said. It never reaches the chat bubble, the turn outbox or memory.
 */
internal object ToolReplay {
    const val CALLS_PER_TURN = 16
    private const val ARGS_LIMIT = 600
    private const val RESULT_LIMIT = 400
    private const val TEXT_LIMIT = 160

    fun record(call: Part.ToolCall, result: Part.ToolResult): PersonalToolRecord {
        // Replayed arguments must be a JSON object; a provider rejects anything else.
        val args = parseObject(call.argsJson)?.let { if (call.argsJson.length <= ARGS_LIMIT) call.argsJson else compact(it, ARGS_LIMIT) } ?: "{}"
        val content = if (result.content.length <= RESULT_LIMIT) result.content
            else parseObject(result.content)?.let { compact(it, RESULT_LIMIT) } ?: result.content.take(RESULT_LIMIT)
        return PersonalToolRecord(call.copy(argsJson = args, opaque = null), Part.ToolResult(call.id, content, result.isError))
    }

    /** A task is always visible to the model as the delegate_task call that made it, also when that call was not recorded. */
    fun delegated(task: PersonalTask): PersonalToolRecord {
        val id = "task_" + task.id.filter(Char::isLetterOrDigit).take(32)
        val args = buildJsonObject { put("title", task.title); put("goal", task.goal) }.toString()
        return record(Part.ToolCall(id, "delegate_task", args), Part.ToolResult(id, PersonalAgent.jsonResult("task_id", task.id), false))
    }

    /** The task a recorded delegate_task call created. */
    fun taskId(record: PersonalToolRecord): String? =
        record.takeIf { it.call.name == "delegate_task" && !it.result.isError }?.let { parseObject(it.result.content)?.wireString("task_id") }

    /** Flags, ids, status and short text survive; nested and bulky values are dropped and marked. */
    private fun compact(root: JsonObject, limit: Int): String {
        var kept = shorten(root, 0) as JsonObject
        while (kept.toString().length > limit && kept.size > 1) {
            val longest = kept.entries.filter { it.key != "truncated" }.maxByOrNull { it.value.toString().length } ?: break
            kept = JsonObject(kept - longest.key + ("truncated" to JsonPrimitive(true)))
        }
        return kept.toString()
    }

    private fun shorten(value: JsonElement, depth: Int): JsonElement? = when (value) {
        is JsonPrimitive -> if (value.isString && value.content.length > TEXT_LIMIT) JsonPrimitive(value.content.take(TEXT_LIMIT) + "…") else value
        is JsonArray -> value.takeIf { it.size <= 6 && it.all { item -> item is JsonPrimitive } }?.let { JsonArray(it.mapNotNull { item -> shorten(item, depth) }) }
        is JsonObject -> if (depth > 1) null else {
            val members = value.mapNotNull { (key, member) -> shorten(member, depth + 1)?.let { key to it } }.toMap()
            JsonObject(if (members.size < value.size) members + ("truncated" to JsonPrimitive(true)) else members)
        }
    }
}
