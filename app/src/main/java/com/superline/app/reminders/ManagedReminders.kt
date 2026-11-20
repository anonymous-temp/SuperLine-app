package com.superline.app.reminders

import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.trigger.TriggerDefinition
import java.time.OffsetDateTime
import kotlinx.serialization.json.*

/** A server receipt can be replayed before or after Mika retires a one-shot plan. */
internal class ManagedReminders(
    private val recorded: (String) -> Boolean,
    private val record: (String) -> Unit,
    private val enqueue: (TriggerDefinition) -> Unit,
) {
    @Synchronized fun accept(owner: String, name: String, result: McpResult) {
        if (name == "reminder_set") data(result)?.let { schedule(owner, it) }
    }

    @Synchronized fun recover(owner: String, result: McpResult) {
        val pending = data(result)?.get("reminders") as? JsonArray ?: return
        pending.filterIsInstance<JsonObject>().forEach { schedule(owner, it) }
    }

    private fun data(result: McpResult): JsonObject? {
        if (result.isError || result.transportFailure) return null
        val envelope = result.structuredContent
            ?: runCatching { Json.parseToJsonElement(result.text) as? JsonObject }.getOrNull() ?: return null
        return (envelope["data"] as? JsonObject)?.takeIf { envelope["ok"] == JsonPrimitive(true) }
    }

    private fun schedule(owner: String, data: JsonObject) {
        val serverId = (data["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { it > 0 } ?: return
        val whenText = (data["at"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return
        val at = runCatching { OffsetDateTime.parse(whenText).toInstant().toEpochMilli() }
            .getOrNull()?.takeIf { it >= 0 } ?: return
        val text = (data["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.isNotBlank() } ?: return
        val id = "sl-reminder-$owner-$serverId"
        if (recorded(id)) return
        enqueue(TriggerDefinition(id = id, threadId = id, goal = text, nextAtMs = at, reminderText = text))
        record(id)
    }
}
