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
    private val ownsNative: (String) -> Boolean = { false },
) {
    @Synchronized fun accept(owner: String, name: String, result: McpResult) {
        if (name == "reminder_set") data(result)?.let { schedule(owner, it) }
    }

    fun takenOver(owner: String, serverId: Long?) =
        serverId?.takeIf { it > 0 }?.let { ownsNative(reminderKey(owner, it)) } == true

    suspend fun recoverAll(owner: String, active: () -> Boolean, fetch: suspend (String?) -> McpResult?) {
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            if (!active()) return
            val page = fetch(cursor)?.let(::data) ?: return
            if (!active()) return
            recoverPage(owner, page, active)
            cursor = (page["next_reminder_cursor"] as? JsonPrimitive)?.takeUnless { it == JsonNull }
                ?.content?.takeIf { it.isNotBlank() && it.length <= 128 }
        } while (cursor != null && seen.add(cursor))
    }

    @Synchronized private fun recoverPage(owner: String, page: JsonObject, active: () -> Boolean) {
        val pending = page["reminders"] as? JsonArray ?: return
        for (entry in pending.filterIsInstance<JsonObject>()) {
            if (!active()) return
            schedule(owner, entry)
        }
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
        val id = reminderKey(owner, serverId)
        if (recorded(id)) return
        enqueue(TriggerDefinition(id = id, threadId = id, goal = text, nextAtMs = at, reminderText = text))
        record(id)
    }
}


/** A reminder tool call that moved or removed a reminder on the server (a refused or failed call changed nothing). */
internal fun changesReminders(name: String, result: McpResult): Boolean =
    name in setOf("reminder_change", "reminder_cancel") && !result.isError && !result.transportFailure

internal fun reminderKey(owner: String, id: Long) = "sl-reminder-$owner-$id"

internal fun canDeliverMedicalReminder(id: String, owner: String?, enabled: Boolean): Boolean =
    enabled && owner != null && id.substringAfterLast('-').toLongOrNull()?.let { it > 0 && id == reminderKey(owner, it) } == true
