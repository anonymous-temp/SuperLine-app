package com.superline.app.reminders

import com.wangzan101.mika.core.trigger.MemoryTriggerStore
import com.wangzan101.mika.core.trigger.TriggerEngine
import com.wangzan101.mika.core.trigger.TriggerWindowState
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpcomingRemindersTest {
    private val owner = "test-owner"
    private val start = Instant.parse("2026-11-28T00:00:00Z").toEpochMilli()

    @Test fun snapshotRunsThroughTheOneShotEngineAtTheOffsetAdjustedTime() {
        val raw = """{"reminders":[{"id":41,"due_at":"2026-11-28T10:00:00+08:00","title":"Reminder","body":"Drink water"}]}"""
        val plans = upcomingReminderPlans(owner, Json.parseToJsonElement(raw).jsonObject)
        val plan = plans.single()
        val due = Instant.parse("2026-11-28T02:00:00Z").toEpochMilli()
        assertEquals(due, plan.nextAtMs)
        assertEquals("Reminder", plan.goal)
        assertEquals("Drink water", plan.reminderText)
        val store = MemoryTriggerStore()
        val armed = mutableListOf<Long?>()
        var delivered = 0
        val engine = TriggerEngine(store, armed::add) { _, window ->
            delivered++
            store.mark(window.key, TriggerWindowState.Delivered)
            store.retireDeliveredOneShots()
        }
        reconcileReminderPlans(owner, start, emptyList(), plans) { false }.upsert.forEach(store::upsert)
        engine.rearm(start)
        assertEquals(due, armed.last())
        engine.fire(due - 1)
        assertEquals(0, delivered)
        engine.fire(due)
        engine.fire(due)
        assertEquals(1, delivered)
        assertTrue(store.all().isEmpty())
        assertTrue(reconcileReminderPlans(owner, start, emptyList(), plans) { it == plan.id }.upsert.isEmpty())
    }

    @Test fun snapshotCancelsMissingPlansAndReplacesChangesOnlyWithinTheOwnerWindow() {
        val existing = upcomingReminderPlans(owner, Json.parseToJsonElement("""
            {"reminders":[
                {"id":41,"due_at":"2026-11-28T10:00:00+08:00","title":"One","body":"First"},
                {"id":42,"due_at":"2026-11-28T11:00:00+08:00","title":"Two","body":"Second"}
            ]}
        """).jsonObject)
        val changed = existing.last().copy(nextAtMs = existing.last().nextAtMs + 1000, reminderText = "Updated")
        val otherOwner = existing.first().copy(id = reminderKey("another-owner", 41))
        val oldDue = existing.first().copy(id = reminderKey(owner, 43), nextAtMs = start - 1)
        val farFuture = existing.first().copy(id = reminderKey(owner, 44), nextAtMs = start + 8 * 86_400_000L)
        val result = reconcileReminderPlans(owner, start, existing + listOf(otherOwner, oldDue, farFuture), listOf(changed)) { false }
        assertEquals(listOf(existing.first().id), result.remove)
        assertEquals(listOf(changed), result.upsert)
        assertTrue(reconcileReminderPlans(owner, start, result.upsert, listOf(changed)) { false }.upsert.isEmpty())
    }

    @Test fun pollingAndPeriodicRefreshShareTheSameThrottleAndRespectSessionChanges() = runBlocking {
        var elapsed = 100L
        var fetches = 0
        val refresh = ReminderRefresh { elapsed }
        suspend fun poll(session: Long, active: Boolean = true) =
            refresh.run(owner, session, { active }) { fetches++ }
        poll(1, false)
        assertEquals(0, fetches)
        poll(1)
        poll(1)
        elapsed += REMINDER_REFRESH_MS - 1
        poll(1)
        assertEquals(1, fetches)
        elapsed++
        poll(1)
        assertEquals(2, fetches)
        poll(2)
        assertEquals(3, fetches)
    }

    // A reminder the person just moved or cancelled is matched to the server's list at once, inside the throttle window.
    @Test fun aChangedOrCancelledReminderRefreshesAtOnce() = runBlocking {
        var fetches = 0
        val refresh = ReminderRefresh { 100L }
        refresh.run(owner, 1, { true }) { fetches++ }
        refresh.run(owner, 1, { true }) { fetches++ }
        assertEquals(1, fetches)
        refresh.run(owner, 1, { true }, force = true) { fetches++ }
        assertEquals(2, fetches)
        val changed = com.wangzan101.mika.core.cap.mcp.McpResult("""{"ok":true,"data":{"id":41,"status":"changed"}}""")
        assertTrue(changesReminders("reminder_change", changed))
        assertTrue(changesReminders("reminder_cancel", changed))
        assertFalse(changesReminders("reminder_set", changed))
        assertFalse(changesReminders("reminder_cancel", com.wangzan101.mika.core.cap.mcp.McpResult("x", isError = true)))
    }

    @Test fun malformedSnapshotCannotBeInterpretedAsAnEmptySchedule() {
        val malformed = """{"reminders":[{"id":41,"due_at":"2026-11-28","title":"Reminder","body":"Reminder"}]}"""
        assertFalse(runCatching { upcomingReminderPlans(owner, Json.parseToJsonElement(malformed).jsonObject) }.isSuccess)
    }
}
