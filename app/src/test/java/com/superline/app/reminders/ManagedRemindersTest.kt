package com.superline.app.reminders

import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.trigger.MemoryTriggerStore
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerEngine
import com.wangzan101.mika.core.trigger.TriggerWindowState
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ManagedRemindersTest {
    @Test fun farFutureChangeAndCancellationRetryAfterRestartById() {
        val pending = mutableMapOf<String, ReminderMutation>()
        val local = mutableMapOf<String, ReminderMutation>()
        var unavailable = true
        fun bridge() = ManagedReminders({ false }, {}, {},
            saveMutation = { pending[it.id] = it },
            pendingMutations = { pending.values.toList() },
            completeMutation = { pending.remove(it) },
            applyMutation = { change ->
                check(!unavailable)
                if (change.cancelled) local.remove(change.id) else local[change.id] = change
            },
        )
        val id = reminderKey("owner", 41)
        bridge().accept("owner", "reminder_change", receipt(41, "2027-01-01T10:00:00+08:00"))
        assertTrue(local.isEmpty())
        assertEquals(setOf(id), pending.keys)
        unavailable = false
        bridge().retryMutations("owner")
        assertEquals(Instant.parse("2027-01-01T02:00:00Z").toEpochMilli(), local.getValue(id).at)
        assertTrue(pending.isEmpty())

        val refused = McpResult("""{"ok":false,"data":{"id":41}}""")
        bridge().accept("owner", "reminder_cancel", refused)
        assertTrue(id in local)
        bridge().accept("owner", "reminder_cancel", McpResult("""{"ok":true,"data":{"id":41}}"""))
        assertTrue(local.isEmpty())
        assertTrue(pending.isEmpty())
    }

    @Test fun replayedServerIdsStayDeduplicatedAfterNativePlanRetiresAndProcessRestarts() {
        val recorded = mutableSetOf<String>()
        val enqueued = mutableListOf<TriggerDefinition>()
        fun bridge() = ManagedReminders({ it in recorded }, { recorded.add(it) }, { enqueued.add(it) })
        val receipt = receipt(41)
        bridge().apply {
            accept("patient-a", "reminder_set", receipt)
            accept("patient-a", "reminder_set", receipt)
        }
        val plan = enqueued.single()
        assertEquals(plan.id, plan.threadId)
        assertEquals(Instant.parse("2026-11-20T02:00:00Z").toEpochMilli(), plan.nextAtMs)
        assertEquals("喝水", plan.reminderText)
        assertNull(plan.intervalMs)
        enqueued.clear()

        bridge().apply {
            accept("patient-a", "reminder_set", receipt)
            accept("patient-a", "reminder_set", receipt(42))
            accept("patient-b", "reminder_set", receipt)
        }
        assertEquals(2, enqueued.size)
        assertNotEquals(enqueued[0].id, enqueued[1].id)
    }

    @Test fun recoveredReceiptUsesMikaOneShotAtTheDueTime() = runBlocking {
        val recorded = mutableSetOf<String>()
        val native = MemoryTriggerStore()
        val bridge = ManagedReminders({ it in recorded }, { recorded.add(it) }, native::upsert)
        bridge.recoverAll("patient-a", { true }) {
            McpResult("""{"ok":true,"data":{"reminders":[
                {"id":41,"at":"2026-11-20T10:00:00+08:00","text":"喝水"}]}}""")
        }
        val messages = mutableListOf<String>()
        val engine = TriggerEngine(native, {}) { trigger, window ->
            messages += checkNotNull(trigger.reminderText)
            native.mark(window.key, TriggerWindowState.Delivered)
            native.retireDeliveredOneShots()
        }
        val due = native.all().single().nextAtMs
        engine.fire(due - 1)
        assertTrue(messages.isEmpty())
        engine.fire(due)
        bridge.accept("patient-a", "reminder_set", receipt(41))
        engine.fire(due + 1)
        assertEquals(listOf("喝水"), messages)
        assertTrue(native.all().isEmpty())
    }

    @Test fun failuresAndUnrelatedToolsCannotScheduleAnAlarm() {
        val bridge = ManagedReminders({ false }, { fail() }, { fail() })
        bridge.accept("patient", "today", receipt(41))
        bridge.accept("patient", "reminder_set", receipt(41).copy(isError = true))
        bridge.accept("patient", "reminder_set", receipt(0))
        bridge.accept("patient", "reminder_set", receipt(41, "2026-11-20"))
        bridge.accept("patient", "reminder_set", McpResult("""{"ok":false,"data":{"id":41}}"""))
    }

    @Test fun recoveryFetchesTheEleventhReminderAndInboxSkipsOnlyAnOwnedId() = runBlocking {
        val recorded = mutableSetOf<String>()
        val native = MemoryTriggerStore()
        val bridge = ManagedReminders({ it in recorded }, { recorded.add(it) }, native::upsert,
            ownsNative = { native.get(it)?.enabled == true })
        val visits = mutableListOf<String?>()
        bridge.recoverAll("patient-a", { true }) { cursor ->
            visits.add(cursor)
            val entries = (if (cursor == null) 1..10 else 11..11).joinToString(",") {
                """{"id":$it,"at":"2026-11-20T10:00:00+08:00","text":"喝水"}"""
            }
            val next = if (cursor == null) kotlinx.serialization.json.JsonPrimitive("page-2").toString() else "null"
            McpResult("""{"ok":true,"data":{"reminders":[$entries],"next_reminder_cursor":$next}}""")
        }
        assertEquals(listOf(null, "page-2"), visits)
        assertEquals(11, native.all().size)
        assertTrue(bridge.takenOver("patient-a", 11))
        assertFalse(bridge.takenOver("patient-b", 11))
        assertFalse(bridge.takenOver("patient-a", null))
        native.remove("sl-reminder-patient-a-11")
        assertFalse(bridge.takenOver("patient-a", 11))
    }

    @Test fun medicalReminderDeliveryRequiresTheCurrentPatientAndEffectiveSwitch() {
        val id = "sl-reminder-owner-a-41"
        assertTrue(canDeliverMedicalReminder(id, "owner-a", true))
        assertFalse(canDeliverMedicalReminder(id, "owner-a", false))
        assertFalse(canDeliverMedicalReminder(id, "owner-b", true))
        assertFalse(canDeliverMedicalReminder(id, null, true))
    }

    private fun receipt(id: Int, at: String = "2026-11-20T10:00:00+08:00") =
        McpResult("""{"ok":true,"data":{"id":$id,"at":"$at","text":"喝水"}}""")
}
