package com.wangzan101.mika.ui

import com.superline.app.projectRoot
import com.wangzan101.mika.chat.ConversationSummary
import com.wangzan101.mika.chat.ui.CurrentConversation
import com.wangzan101.mika.chat.ui.drawerSections
import com.wangzan101.mika.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId

/**
 * R14: the drawer lists every conversation, a task superline handed off included.
 * R16: with the medical layer on there is one assistant: no entry leads to Mika's own chat; the pencil starts a
 * conversation with superline, and the conversation list is headed by hers.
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
        // superline's chat follows its running task, so that conversation is the current one when the drawer opens from her chat.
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
        val drawer = ui.resolve("../chat/ui/ChatDrawer.kt").readText()
        // The header still words its status line by mode; no list or button condition carries the layer any more.
        for (condition in listOf("!medical &&", "&& !medical")) assertFalse(condition, condition in drawer)
        assertFalse("delegatedTaskIds" in drawer)
        val screen = ui.resolve("../chat/ui/ChatScreen.kt").readText()
        for (word in listOf("taskOnly", "taskDetail", "answerOnly", "forceSteer")) assertFalse(word, word in screen)
        // R16: no pill leads back to or out of an ordinary chat any more.
        assertFalse("return-to-personal" in screen)
        assertFalse("回到 SuperLine" in screen)
        assertFalse("forceSteer" in ui.resolve("../chat/ui/ChatViewModel.kt").readText())
        val main = ui.resolve("MainActivity.kt").readText()
        for (word in listOf("taskDetail", "delegatedTaskIds")) assertFalse(word, word in main)
    }

    /** R16: nothing with the layer on opens the ordinary assistant: not the drawer's pencil, not the entry, not the page's own pencil. */
    @Test fun withTheLayerOnEveryEntryOpensXiaoyinNotMikasChat() {
        val ui = projectRoot().resolve("app/src/main/java/com/wangzan101/mika/ui")
        val main = ui.resolve("MainActivity.kt").readText()
        assertFalse("onReturnToPersonal" in main)
        // The pencil of the drawer and of a task view start a conversation with superline.
        assertTrue("openPersonalChat() }.takeIf { medical && personalRuntime != null }" in main)
        assertTrue("onPersonalNew = personalRuntime?.takeIf { medical }" in main)
        // 「和superline聊天」 is the layer-off entry; with the layer on the list replaces it.
        assertTrue("xiaoyin = personalRuntime?.takeIf { medical }" in main)
        // A task view is headed superline, never the product's name as an assistant.
        val screen = ui.resolve("../chat/ui/ChatScreen.kt").readText()
        assertTrue("if (medical) com.superline.app.Product.ASSISTANT else ChatCopy.APP_TITLE" in screen)
        // Settings › 记忆 opens the one memory page; what Mika keeps beside it is the skills page.
        assertTrue("PatientPageActivity.open(context, PatientPage.Memory)" in main)
        assertTrue("onOpenSkills = { nav.push(Route.Memory) }.takeIf { medical }" in main)
    }

    @Test fun drawerRowsOfTheConversationsWithXiaoyinCarryTheirOwnIdsAndFollowTheSearch() {
        val rows = listOf(
            com.superline.core.personal.PersonalConversationRow("a", "血压的事", 5_000L, false),
            com.superline.core.personal.PersonalConversationRow("b", "挂号", 4_000L, false),
        )
        val drawer = XiaoyinDrawer(rows, current = "b", onOpen = {}, onRename = { _, _ -> }, onDelete = {}, matching = { if (it == "头晕") setOf("a") else emptySet() })
        val all = drawer.drawerRows("", now = 6_000L)
        assertEquals(listOf("xy:a", "xy:b"), all.map { it.id })
        assertEquals(listOf(false, true), all.map { it.current })
        assertEquals("a", xiaoyinConversationId("xy:a"))
        assertEquals(null, xiaoyinConversationId("some-task-conversation"))
        assertEquals(listOf("xy:a"), drawer.drawerRows("头晕", now = 6_000L).map { it.id })
        assertEquals(listOf("xy:b"), drawer.drawerRows("挂", now = 6_000L).map { it.id })
    }
}
