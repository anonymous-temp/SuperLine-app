package com.superline.app.reminders

import com.wangzan101.mika.core.trigger.TriggerDefinition
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal const val REMINDER_REFRESH_MS = 30 * 60 * 1000L
private val upcomingWindowMs = TimeUnit.DAYS.toMillis(7)

/** A malformed snapshot must not cancel any existing alarms. */
internal fun upcomingReminderPlans(owner: String, payload: JsonObject): List<TriggerDefinition> {
    val rows = payload["reminders"] as? JsonArray ?: error("Missing upcoming reminders")
    val plans = rows.map { row ->
        require(row is JsonObject)
        val id = (row["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
            ?: error("Invalid reminder ID")
        val at = OffsetDateTime.parse(row.text("due_at")).toInstant().toEpochMilli()
        val title = row.text("title")
        val body = row.text("body")
        val key = reminderKey(owner, id)
        TriggerDefinition(id = key, threadId = key, goal = title.ifBlank { body }, nextAtMs = at,
            reminderText = body.ifBlank { title })
    }
    require(plans.distinctBy { it.id }.size == plans.size)
    return plans
}

private fun JsonObject.text(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("Invalid reminder field: $key")

internal data class ReminderChanges(val remove: List<String>, val upsert: List<TriggerDefinition>)

internal fun reconcileReminderPlans(
    owner: String,
    now: Long,
    current: List<TriggerDefinition>,
    upcoming: List<TriggerDefinition>,
    delivered: (String) -> Boolean,
): ReminderChanges {
    val old = current.filter { it.reminderText != null && canDeliverMedicalReminder(it.id, owner, true) }
        .associateBy { it.id }
    val next = upcoming.associateBy { it.id }
    // The endpoint covers the next seven days. Leave older due alarms to the trigger engine
    // and preserve local receipts for dates beyond the snapshot's coverage.
    val remove = old.values.filter { it.nextAtMs in now..(now + upcomingWindowMs) && it.id !in next }
        .map { it.id }
    val upsert = upcoming.filter { it != old[it.id] && !delivered(it.id) }
    return ReminderChanges(remove, upsert)
}

/** Launch, the periodic job and inbox polling share one attempt budget per active account scope. */
internal class ReminderRefresh(private val elapsedMs: () -> Long) {
    private val lock = Mutex()
    private data class Attempt(val owner: String, val session: Long, val at: Long)
    private var last: Attempt? = null

    /** [force]: the person just changed or cancelled a reminder, so the pass runs now whatever the last one's age. */
    suspend fun run(owner: String, session: Long, active: () -> Boolean, force: Boolean = false, refresh: suspend () -> Unit) {
        lock.withLock {
            if (!active()) return
            val now = elapsedMs()
            val previous = last
            if (!force && previous != null && previous.owner == owner && previous.session == session &&
                now - previous.at < REMINDER_REFRESH_MS
            ) return
            last = Attempt(owner, session, now)
            refresh()
        }
    }
}
