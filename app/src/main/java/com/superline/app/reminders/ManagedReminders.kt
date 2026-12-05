package com.superline.app.reminders

import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.trigger.TriggerDefinition
import java.time.OffsetDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** A server receipt can be replayed before or after Mika retires a one-shot plan. */
internal class ManagedReminders(
    private val recorded: (String) -> Boolean,
    private val record: (String) -> Unit,
    private val enqueue: (TriggerDefinition) -> Unit,
    private val ownsNative: (String) -> Boolean = { false },
    private val saveMutation: (ReminderMutation) -> Unit = {},
    private val pendingMutations: (String) -> List<ReminderMutation> = { emptyList() },
    private val completeMutation: (String) -> Unit = {},
    private val applyMutation: (ReminderMutation) -> Unit = {},
) {
    private var revision = 0L

    @Synchronized fun revision() = revision

    @Synchronized fun reconcileIfUnchanged(snapshotRevision: Long, reconcile: () -> Unit) {
        if (snapshotRevision == revision) reconcile()
    }

    @Synchronized fun accept(owner: String, name: String, result: McpResult) {
        val data = reminderReceipt(result) ?: return
        when (name) {
            "reminder_set" -> schedule(owner, data)
            "reminder_change", "reminder_cancel" -> {
                val row = data["reminder"] as? JsonObject ?: data
                val serverId = row.reminderId() ?: data.reminderId() ?: return
                val id = reminderKey(owner, serverId)
                val change = ReminderMutation(id, name == "reminder_cancel", row.dueAt(), row.reminderText())
                saveMutation(change)
                tryMutation(change)
            }
        }
    }

    @Synchronized fun retryMutations(owner: String) {
        pendingMutations(owner).filter { canDeliverMedicalReminder(it.id, owner, true) }.forEach(::tryMutation)
    }

    private fun tryMutation(change: ReminderMutation) {
        revision++
        runCatching {
            applyMutation(change)
            record(change.id)
            completeMutation(change.id)
        }
    }

    fun takenOver(owner: String, serverId: Long?) =
        serverId?.takeIf { it > 0 }?.let { ownsNative(reminderKey(owner, it)) } == true

    suspend fun recoverAll(owner: String, active: () -> Boolean, fetch: suspend (String?) -> McpResult?) {
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            if (!active()) return
            val page = fetch(cursor)?.let(::reminderReceipt) ?: return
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

    private fun schedule(owner: String, data: JsonObject) {
        val serverId = data.reminderId() ?: return
        val at = data.dueAt() ?: return
        val text = data.reminderText() ?: return
        val id = reminderKey(owner, serverId)
        if (recorded(id)) return
        enqueue(TriggerDefinition(id = id, threadId = id, goal = text, nextAtMs = at, reminderText = text))
        record(id)
    }
}


@Serializable
internal data class ReminderMutation(val id: String, val cancelled: Boolean, val at: Long?, val text: String?)

private fun reminderReceipt(result: McpResult): JsonObject? {
    if (result.isError || result.transportFailure) return null
    val envelope = result.structuredContent
        ?: runCatching { Json.parseToJsonElement(result.text) as? JsonObject }.getOrNull() ?: return null
    return (envelope["data"] as? JsonObject)?.takeIf { envelope["ok"] == JsonPrimitive(true) }
}

private fun JsonObject.reminderId(): Long? =
    ((get("id") ?: get("reminder_id")) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }

private fun JsonObject.dueAt(): Long? =
    ((get("at") ?: get("due_at")) as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { text ->
        runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()?.takeIf { it >= 0 }
    }

private fun JsonObject.reminderText(): String? =
    ((get("text") ?: get("body")) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

/** A reminder tool call that moved or removed a reminder on the server. */
internal fun changesReminders(name: String, result: McpResult): Boolean =
    name in setOf("reminder_change", "reminder_cancel") && reminderReceipt(result) != null

internal fun reminderKey(owner: String, id: Long) = "sl-reminder-$owner-$id"

internal fun canDeliverMedicalReminder(id: String, owner: String?, enabled: Boolean): Boolean =
    enabled && owner != null && id.substringAfterLast('-').toLongOrNull()?.let { it > 0 && id == reminderKey(owner, it) } == true
