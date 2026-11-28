package com.superline.core.personal

import com.superline.core.inbox.InboxMessage
import com.superline.core.inbox.acceptInbox
import com.wangzan101.mika.core.personal.PersonalState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalReminderTest {
    private val patient = "P000043"
    private val at = Instant.parse("2026-11-20T01:00:00Z").toEpochMilli()
    private val inbox = InboxMessage(70, at, "reminder", "抽血时间到了", "重复提醒", null, reminderId = 4)

    private fun PersonalState.deliver() =
        recordPersonalReminder(personalReminderId(patient, 4), "抽血\n 记得带材料", at, at + 1000)

    @Test fun r5InboxAloneCommitsVisibleReminderBeforeAcknowledgement() {
        for (text in listOf("抽血时间到了", "提醒：该起身了", "到时间做练习", "该去复诊了")) {
            val message = inbox.copy(speak = text)
            val state = PersonalState().acceptInbox(patient, message, true).acceptInbox(patient, message, true)
            assertTrue(state.messages.single().text.startsWith("提醒："))
            assertEquals(listOf(message.id), state.inbox.pendingAcks)
            assertEquals(1, state.deliver().messages.size)
            val owned = PersonalState().acceptInbox(patient, message, notify = true, nativeAlert = true)
            assertEquals("pending_native_reminder", owned.messages.single().systemType)
            assertEquals(listOf(message.id), owned.inbox.pendingAcks)
            assertTrue(owned.inbox.pendingNotifications.isEmpty())
            val fired = owned.deliver().deliver().acceptInbox(patient, message)
            assertEquals("local_reminder", fired.messages.single().systemType)
            assertTrue(fired.messages.single().text.contains("09:00"))
        }
    }

    @Test fun onlyAnInboxAlertSuppressesTheLocalNotification() {
        val id = personalReminderId(patient, 4)
        val state = PersonalState()
        assertTrue(state.acceptInbox(patient, inbox, notify = true).hasInboxReminder(id))
        assertFalse(state.acceptInbox(patient, inbox, nativeAlert = true).hasInboxReminder(id))
        assertFalse(state.deliver().hasInboxReminder(id))
    }

    @Test fun repeatsAndInboxReplayKeepOneDatedLocalReminder() {
        val state = PersonalState().deliver().deliver().acceptInbox(patient, inbox, notify = true)
        assertEquals("提醒：抽血 记得带材料（2026-11-20 09:00）", state.messages.single().text)
        assertEquals("2026-11-20T09:00:01+08:00", state.messages.single().serverTime)
        assertEquals(70L, state.inbox.cursor)
        assertEquals(listOf(70L), state.inbox.pendingAcks)
        assertTrue(state.inbox.pendingNotifications.isEmpty())
        assertTrue(state.inbox.followups.isEmpty())
    }

    @Test fun inboxFallbackAndLaterAlarmShareTheSameReminderIdentity() {
        val state = PersonalState().acceptInbox(patient, inbox, notify = true).deliver()
        assertEquals("提醒：抽血 记得带材料（2026-11-20 09:00）", state.messages.single().text)
        assertEquals(personalReminderId(patient, 4), state.messages.single().id)
        assertEquals(listOf(70L), state.inbox.pendingNotifications)
        assertTrue(state.inbox.followups.isEmpty())
    }
}
