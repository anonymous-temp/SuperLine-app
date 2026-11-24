package com.wangzan101.mika.ui

import com.superline.app.projectRoot
import com.wangzan101.mika.chat.ConversationSummary
import com.wangzan101.mika.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId

/**
 * R14: with the medical layer on, Mika's regular chat stays reachable as in Mika with the personal assistant enabled.
 * The drawer lists every conversation, a task 小茵 handed off included, and offers a new conversation.
 */
class MedicalChatAccessTest {
    @get:Rule val texts = ChineseTexts()
    private val zone = ZoneId.of("Asia/Shanghai")

    /** The list the drawer builds now gets every conversation; before, the handed-off ones were taken out first. */
    @Test fun aHandedOffTasksConversationIsListedLikeAnyOther() {
        val all = listOf(
            ConversationSummary("regular", "附近的川菜", 40L),
            ConversationSummary("handed-running", "存联系人", 30L),
            ConversationSummary("handed-done", "查看安卓版本", 20L),
            ConversationSummary("pinned", "明天的高铁票", 10L, pinnedAt = 5L),
        )
        // 小茵's chat follows its running task, so that conversation is the current one when the drawer opens from her chat.
        val current = CurrentConversation("handed-running", running = true, title = "存联系人", subtitle = "点击 · 通讯录")
        val sections = drawerSections(all, current, others = emptyList(), otherTitle = { null }, canSwitch = true, now = 100L, zone = zone)
        assertEquals(listOf("handed-running"), sections.running.map { it.id })
        assertTrue(sections.running.single().current)
        assertEquals("点击 · 通讯录", sections.running.single().subtitle)
        assertEquals(listOf("pinned"), sections.pinned.map { it.id })
        assertEquals(listOf("regular", "handed-done"), sections.recent.map { it.id })
        assertTrue(sections.recent.all { it.enabled })
        // Running in another conversation while a regular chat is on screen: listed under 进行中, and it can be opened.
        val elsewhere = drawerSections(all, CurrentConversation("regular", false, "附近的川菜", ""), others = listOf("handed-running"),
            otherTitle = { null }, canSwitch = true, now = 100L, zone = zone)
        assertEquals(listOf("handed-running"), elsewhere.running.map { it.id })
        assertTrue(elsewhere.running.single().enabled)
        assertEquals(listOf("regular", "handed-done"), elsewhere.recent.map { it.id })
    }

    /** The switches that hid Mika's chat in medical mode are gone from the drawer, the chat screen and the chat model. */
    @Test fun noMedicalSwitchHidesTheRegularChat() {
        val ui = projectRoot().resolve("app/src/main/java/com/wangzan101/mika/ui")
        val drawer = ui.resolve("ChatDrawer.kt").readText()
        // The header still words its status line by mode; no list or button condition carries the layer any more.
        for (condition in listOf("!medical &&", "&& !medical")) assertFalse(condition, condition in drawer)
        assertFalse("delegatedTaskIds" in drawer)
        val screen = ui.resolve("ChatScreen.kt").readText()
        for (word in listOf("taskOnly", "taskDetail", "answerOnly", "forceSteer")) assertFalse(word, word in screen)
        assertTrue("return-to-personal" in screen)
        assertFalse("forceSteer" in ui.resolve("ChatViewModel.kt").readText())
        val main = ui.resolve("MainActivity.kt").readText()
        for (word in listOf("taskDetail", "delegatedTaskIds")) assertFalse(word, word in main)
    }
}
