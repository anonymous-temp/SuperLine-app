package com.superline.core.inbox

import com.wangzan101.mika.core.personal.PersonalState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class InboxNotificationPolicyTest {
    private val patient = "P000043"
    private val event = InboxMessage(77, 10, "news", "SuperLine 收到了一条新消息。", "", null)

    @Test fun queuesOnlyNewVisibleBackgroundMessagesInTheDeliveryTransaction() {
        val background = PersonalState().acceptInbox(patient, event, notify = true)
        assertEquals(listOf(77L), background.inbox.pendingNotifications)
        assertEquals("inbox:77", background.messages.single().id)
        assertEquals(background, background.acceptInbox(patient, event, notify = true))
        assertTrue(background.acceptInbox(patient, event.copy(id = 78), notify = false)
            .inbox.pendingNotifications.none { it == 78L })
        val greeted = PersonalState(greetingShown = true)
            .acceptInbox(patient, event.copy(kind = "greeting"), notify = true)
        assertTrue(greeted.inbox.pendingNotifications.isEmpty())
    }

    @Test fun crashAfterDisplayReusesStableIdentifierAndPermissionDenialPreservesChat() = runBlocking {
        var state = PersonalState().acceptInbox(patient, event, notify = true)
        var failCommit = true
        val platformTags = mutableSetOf<String>()
        val attempts = mutableListOf<String>()
        suspend fun drain(visible: Boolean, permitted: Boolean) = InboxNotificationPolicy.drain(
            patient, state.inbox.pendingNotifications, visible = { visible },
            show = { _, tag ->
                if (permitted) {
                    attempts += tag
                    platformTags += tag
                }
            },
            complete = { id ->
                if (failCommit) { failCommit = false; throw java.io.IOException() }
                state = state.copy(inbox = state.inbox.notificationCompleted(id))
            },
        )
        drain(visible = false, permitted = true)
        assertEquals(listOf(77L), state.inbox.pendingNotifications)
        drain(visible = false, permitted = true)
        assertEquals(2, attempts.size)
        assertEquals(1, platformTags.size)
        assertNotEquals(platformTags.single(), InboxNotificationPolicy.tag(patient, 78))
        assertNotEquals(platformTags.single(), InboxNotificationPolicy.tag("P000044", 77))
        state = state.acceptInbox(patient, event.copy(id = 78), notify = true)
        drain(visible = false, permitted = false)
        state = state.acceptInbox(patient, event.copy(id = 79), notify = true)
        drain(visible = true, permitted = true)
        assertEquals(2, attempts.size)
        assertEquals(3, state.messages.size)
        assertTrue(state.inbox.pendingNotifications.isEmpty())
    }
}
