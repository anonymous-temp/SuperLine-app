package com.superline.core.personal

import com.superline.core.inbox.InboxMessage
import com.superline.core.inbox.acceptInbox
import com.wangzan101.mika.core.personal.PersonalState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalReminderTest {
    private val patient = "P000043"
    private val at = Instant.parse("2026-11-20T01:00:00Z").toEpochMilli()
    private val inbox = InboxMessage(70, at, "reminder", "抽血时间到了", "重复提醒", null, reminderId = 4)

    private fun PersonalState.deliver() =
        recordPersonalReminder(personalReminderId(patient, 4), "抽血\n 记得带材料", at, at + 1000)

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
