package com.superline.core.personal

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import java.util.UUID
import kotlinx.serialization.json.*

/**
 * Forgetting or changing one remembered line from the chat. The model decides when the patient asks for it; the
 * work is done by the memory service and the tool result is the service's own outcome.
 */
internal object MemoryEdit {
    const val FORGET = "forget_memory"
    const val UPDATE = "update_memory"
    val names = setOf(FORGET, UPDATE)

    private fun spec(name: String, description: String, fields: Map<String, String>) = ToolSpec(name, description,
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                fields.forEach { (key, value) -> putJsonObject(key) { put("type", "string"); put("description", value) } }
            }
            putJsonArray("required") { fields.keys.forEach { add(it) } }
            put("additionalProperties", false)
        }.toString())

    val tools = listOf(
        spec(FORGET, "忘掉长期记忆里的一条。用户要求忘掉、删掉或别再提某件记住的事时用。", mapOf("text" to "要忘掉的那条说的是什么")),
        spec(UPDATE, "把长期记忆里的一条改成新的说法。用户更正记住的事时用。", linkedMapOf(
            "old" to "原来记的那条说的是什么", "new" to "改后的完整说法，例如「复查偏好的时间是周三上午」")),
    )

    /** One call, one write: the same call in the same patient turn reuses its request ID. */
    suspend fun run(memory: PersonalMemory, call: Part.ToolCall, source: PersonalMessage): MemoryChange {
        val args = parseObject(call.argsJson) ?: return MemoryChange("not_found")
        val identity = JsonArray(listOf(JsonPrimitive(source.id), JsonPrimitive(call.name), canonicalJson(args)))
        val requestId = "pw-" + UUID.nameUUIDFromBytes(identity.toString().toByteArray(Charsets.UTF_8))
        fun arg(name: String) = args.wireString(name)?.trim().orEmpty()
        return if (call.name == FORGET) memory.forget(arg("text"), requestId)
        else memory.update(arg("old"), null, arg("new"), arg("new"), source.text, requestId)
    }

    /**
     * What the model reads back: the service's status, the line as it is remembered now, and the close matches when
     * the patient must choose. A forgotten or replaced line is not handed back.
     */
    fun result(change: MemoryChange): String = buildJsonObject {
        put("status", change.stage)
        if (change.stage != "forgotten") change.text?.let { put("text", it) }
        if (change.candidates.isNotEmpty()) putJsonArray("candidates") { change.candidates.forEach { add(it) } }
    }.toString()

    fun done(change: MemoryChange) = change.stage in setOf("forgotten", "updated")

    /** The call as it is kept for replay: that it was made and the new wording, never the line forgotten or replaced. */
    fun replayed(call: Part.ToolCall): Part.ToolCall =
        call.copy(argsJson = JsonObject(parseObject(call.argsJson).orEmpty().filterKeys { it == "new" }).toString())

    /** The line the patient described, as the model passed it. */
    fun topic(call: Part.ToolCall): String? =
        parseObject(call.argsJson)?.wireString(if (call.name == FORGET) "text" else "old")?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * What was just forgotten or replaced must not come back from this device's own transcript, the tool calls
     * replayed with it, the summary or a turn still waiting to be delivered. [keep] is the message that asked for the change.
     */
    fun redact(state: PersonalState, change: MemoryChange, topic: String?, keep: String): PersonalState {
        val gone = if (change.stage == "updated") change.previous else change.text
        val phrases = listOfNotNull(gone, change.original).map(String::trim).filter { it.length >= 4 }.distinct()
        val subject = topic?.takeIf { it.length >= 3 }
        if (phrases.isEmpty() && subject == null) return state
        fun redact(text: String, withSubject: Boolean): String {
            var out = text
            for (phrase in phrases) out = out.replace(phrase, REDACTED)
            if (withSubject && subject != null) {
                out = out.split(sentenceEnd).joinToString("") { sentence -> if (subject in sentence) REDACTED_SENTENCE else sentence }
            }
            return out
        }
        fun gone(text: String) = phrases.any { it in text }
        return state.copy(
            messages = state.messages.map { m ->
                if (m.id == keep) m else m.copy(
                    text = if (gone(m.text)) redact(m.text, false) else m.text,
                    // A recorded call that carried the line (the remember that stored it) is not replayed any more.
                    toolCalls = m.toolCalls.filterNot { gone(it.call.argsJson) || gone(it.result.content) },
                )
            },
            summary = redact(state.summary, true),
            turnOutbox = state.turnOutbox.mapNotNull { turn ->
                val kept = turn.parts.filter { part -> phrases.none { it in part.text } }
                if (kept.size == turn.parts.size) turn else if (kept.none { it.role == "user" }) null else turn.copy(parts = kept)
            },
        )
    }

    private val sentenceEnd = Regex("(?<=[。！？!?；;\\n])")
    private const val REDACTED = "（已忘掉的内容）"
    private const val REDACTED_SENTENCE = "（这一条已忘掉。）"
}
