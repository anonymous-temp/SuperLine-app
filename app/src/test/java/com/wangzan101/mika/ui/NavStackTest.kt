package com.wangzan101.mika.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavStackTest {
    @Test fun managedPersonalHomeOpensNormalChatAndNativeReminderLinks() {
        val nav = NavStack(root = Route.Personal)
        val opened = mutableListOf<String>()
        for (id in listOf("ordinary-chat", "delegated-task", "sl-reminder-patient-41")) {
            nav.push(Route.Plans)
            nav.openConversationEntry(id, opened::add)
            assertEquals(listOf(Route.Personal, Route.Chat), nav.stack)
            assertTrue(nav.back())
        }
        nav.openConversationEntry("personal-main", opened::add)
        assertEquals(listOf(Route.Personal), nav.stack)
        assertEquals(listOf("ordinary-chat", "delegated-task", "sl-reminder-patient-41"), opened)
    }

    @Test fun backReturnsToWhereYouCameFrom() {
        val nav = NavStack()
        assertEquals(Route.Chat, nav.current)
        assertFalse(nav.canGoBack)
        assertFalse(nav.back())

        // 侧栏进记忆,返回回到对话;从设置进记忆,返回回到设置
        nav.push(Route.Memory)
        assertTrue(nav.back())
        assertEquals(Route.Chat, nav.current)
        nav.push(Route.Settings)
        nav.push(Route.Memory)
        assertEquals(listOf(Route.Chat, Route.Settings, Route.Memory), nav.stack)
        nav.back()
        assertEquals(Route.Settings, nav.current)
    }

    @Test fun samePageIsNotPushedTwice() {
        val nav = NavStack()
        nav.push(Route.PhoneSetup)
        nav.push(Route.PhoneSetup)
        assertEquals(listOf(Route.Chat, Route.PhoneSetup), nav.stack)
    }

    @Test fun resetAndChatGoBackToTheRoot() {
        val nav = NavStack(listOf(Route.Settings, Route.Memory))
        assertEquals(listOf(Route.Chat, Route.Settings, Route.Memory), nav.stack)
        nav.push(Route.Chat)
        assertEquals(listOf(Route.Chat), nav.stack)
        nav.push(Route.Plans)
        nav.reset()
        assertEquals(listOf(Route.Chat), nav.stack)
    }

    @Test fun restoredStackAlwaysStartsWithChat() {
        assertEquals(listOf(Route.Chat, Route.Run), NavStack(listOf(Route.Chat, Route.Chat, Route.Run)).stack)
        assertEquals(listOf(Route.Chat), NavStack(emptyList()).stack)
    }

    @Test fun backFromAPageOpenedInTheDrawerReopensTheDrawer() {
        val nav = NavStack()
        nav.pushFromDrawer(Route.Settings)
        nav.push(Route.Memory)
        nav.back()
        assertFalse(nav.reopenDrawer)
        nav.back()
        assertTrue(nav.reopenDrawer)
        nav.drawerReopened()
        assertFalse(nav.reopenDrawer)
    }

    @Test fun pagesNotOpenedFromTheDrawerReturnToChatOnly() {
        val nav = NavStack()
        nav.push(Route.Settings)
        nav.back()
        assertFalse(nav.reopenDrawer)
    }

    @Test fun openingAConversationDoesNotReopenTheDrawer() {
        val nav = NavStack()
        val initialReset = nav.resetSerial
        nav.pushFromDrawer(Route.Plans)
        nav.reset()
        assertEquals(initialReset + 1, nav.resetSerial)
        assertFalse(nav.reopenDrawer)
        nav.push(Route.Settings)
        nav.back()
        assertFalse(nav.reopenDrawer)
    }

    @Test fun switchingTheLayerOnMakesTheAssistantsChatTheBottomPageAndBackNeverReachesMikasChat() {
        val nav = NavStack(listOf(Route.Personal))
        assertEquals(listOf(Route.Chat, Route.Personal), nav.stack)
        nav.rootIs(Route.Personal)
        assertEquals(listOf(Route.Personal), nav.stack)
        assertFalse(nav.canGoBack)
        // A task view opened from the list, then back: 小茵's chat, never an ordinary chat.
        nav.show(Route.Chat)
        assertEquals(listOf(Route.Personal, Route.Chat), nav.stack)
        assertTrue(nav.back())
        assertEquals(Route.Personal, nav.current)
        nav.push(Route.Settings)
        nav.rootIs(Route.Chat)
        assertEquals(listOf(Route.Chat, Route.Settings), nav.stack)
    }
}
