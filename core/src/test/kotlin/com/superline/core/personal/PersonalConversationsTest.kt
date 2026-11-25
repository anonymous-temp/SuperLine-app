package com.superline.core.personal

import com.superline.core.inbox.InboxMessage
import com.superline.core.inbox.acceptInbox
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.personal.PersonalActions
import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.core.personal.PersonalStore
import com.wangzan101.mika.core.personal.PersonalTask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PersonalConversationsTest {
    private class Store(initial: PersonalState = PersonalState()) : PersonalStore {
        override val state = MutableStateFlow(initial)
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private class Memory : PersonalTextRecord {
        var text: String? = null
        override fun read() = text
        override fun write(text: String) { this.text = text }
    }

    private class Disk {
        val stores = HashMap<String, Store>()
        val removed = mutableListOf<String>()
    }

    private fun user(id: String, text: String, at: Long) = PersonalMessage(id, "user", text, at)
    private fun reply(id: String, text: String, at: Long) = PersonalMessage(id, "assistant", text, at)

    private var ids = 0
    private fun hub(record: Memory, disk: Disk, now: () -> Long = { 1_000L }, discover: () -> List<String> = { emptyList() }) =
        PersonalConversations(record, { id -> disk.stores.getOrPut(id) { Store() } }, { disk.removed += it }, discover, now, { "c${++ids}" })

    @Test fun theEarlierSingleTranscriptBecomesTheFirstConversationWithoutMoving() {
        val disk = Disk()
        disk.stores["main"] = Store(PersonalState(messages = listOf(
            user("m1", "上周四的化验单帮我看一下", 10), reply("m2", "好的", 20))))
        val record = Memory()
        val conversations = hub(record, disk)
        val row = conversations.rowsNow().single()
        assertEquals("main", row.id)
        assertEquals("上周四的化验单帮我看一下", row.title)
        assertEquals(20L, row.updatedAt)
        // The list is written, and a second start reads it back with the same single entry.
        assertNotNull(record.text)
        assertEquals(listOf("main"), hub(record, disk).ids)
        assertTrue(disk.removed.isEmpty())
    }

    @Test fun aListThatCannotBeReadIsRebuiltFromTheFilesFound() {
        val disk = Disk()
        val record = Memory().apply { text = "{broken" }
        val conversations = hub(record, disk, discover = { listOf("older") })
        assertEquals(listOf("main", "older"), conversations.ids)
    }

    @Test fun longTitlesAreCutAndAnUnspokenConversationIsNew() {
        val state = PersonalState(messages = listOf(user("a", "一二三四五六七八九十一二三四五六七八九十零", 1)))
        assertEquals("一二三四五六七八九十一二三四五六七八九十…", PersonalConversations.titleOf(state))
        assertEquals("新对话", PersonalConversations.titleOf(PersonalState()))
    }

    @Test fun thePencilStartsANewConversationButReusesAnEmptyOne() {
        val disk = Disk()
        disk.stores["main"] = Store(PersonalState(messages = listOf(user("m1", "你好", 5))))
        val conversations = hub(Memory(), disk)
        val second = conversations.startNew("main")
        assertEquals(listOf("main", second), conversations.ids)
        // Nobody has spoken in the new one: the pencil again does not pile up another.
        assertEquals(second, conversations.startNew(second))
        assertEquals(2, conversations.ids.size)
        conversations.store(second).update { it.copy(messages = it.messages + user("n1", "新的事", 50)) }
        assertEquals(3, listOf(conversations.startNew(second)).let { conversations.ids.size })
    }

    @Test fun renameAndDeleteKeepAListAndPickTheMostRecentAfterwards() {
        val disk = Disk()
        disk.stores["main"] = Store(PersonalState(messages = listOf(user("m1", "第一件", 5))))
        val conversations = hub(Memory(), disk, now = { 100L })
        val second = conversations.startNew("main")
        conversations.store(second).update { it.copy(messages = it.messages + user("n1", "第二件", 200)) }
        conversations.rename(second, "  复查安排 ")
        assertEquals("复查安排", conversations.rowsNow().first { it.id == second }.title)
        assertEquals(second, conversations.latestId())
        assertEquals("main", conversations.delete(second))
        assertEquals(listOf("main"), conversations.ids)
        assertEquals(listOf(second), disk.removed)
        // Deleting the last one leaves a fresh empty conversation, never an empty list.
        val fresh = conversations.delete("main")
        assertEquals(listOf(fresh), conversations.ids)
        assertTrue(fresh != "main")
    }

    @Test fun anInboxPushLandsInTheMostRecentConversationAndTheCursorIsOne() {
        val disk = Disk()
        disk.stores["main"] = Store(PersonalState(messages = listOf(user("m1", "早一些", 5))))
        val conversations = hub(Memory(), disk)
        val second = conversations.startNew("main")
        conversations.store(second).update { it.copy(messages = it.messages + user("n1", "晚一些", 500)) }
        val target = conversations.inboxTarget()!!
        assertEquals(second, target)
        val message = InboxMessage(7, 600, "news", "有新的消息", "背景", null)
        conversations.store(target).update { it.acceptInbox("P1", message) }
        assertEquals(0, conversations.store("main").state.value.inbox.cursor)
        val journal = conversations.journal()
        assertEquals(7L, journal.cursor)
        assertEquals("P1", journal.patient)
        assertEquals(listOf(7L), journal.pendingAcks)
        // Acknowledged once, it is gone from every conversation.
        conversations.acknowledge(7)
        assertTrue(conversations.journal().pendingAcks.isEmpty())
    }

    @Test fun aTaskIsFoundInTheConversationThatStartedItAndReportsBackThere() = runTest {
        val disk = Disk()
        disk.stores["main"] = Store(PersonalState(messages = listOf(user("m1", "早一些", 5))))
        val conversations = hub(Memory(), disk)
        val second = conversations.startNew("main")
        val task = PersonalTask("t1", "task-conv-1", "查号", "查号目标", "src", 10)
        conversations.store("main").update { it.copy(tasks = listOf(task)) }
        // The newest conversation is another one; the result still goes to the one that started the task.
        assertEquals(second, conversations.latestId())
        assertEquals("main", conversations.holding("task-conv-1"))
        assertEquals(task, conversations.task("task-conv-1"))
        assertNull(conversations.holding("someone-else"))
        val origin = PersonalAgent(conversations.store("main"), backgroundScope, { null as ChatModel? }, object : PersonalActions {
            override fun start(conversationId: String, goal: String) = Unit
            override fun revise(conversationId: String, instruction: String) = ""
            override fun cancel(conversationId: String) = ""
            override fun remember(text: String, quote: String) = ""
            override fun memory() = ""
        })
        origin.updateTask("t1", "completed", result = "查到了")
        assertEquals("查到了", conversations.store("main").state.value.messages.last().text)
        assertTrue(conversations.store(second).state.value.messages.none { it.text == "查到了" })
        // A reminder fired on the phone for that task goes there too, unless the inbox already put its row elsewhere.
        assertTrue(conversations.reminderTarget("task-conv-1") === conversations.store("main"))
        conversations.store(second).update { it.copy(messages = it.messages + PersonalMessage("reminder:P1:3", "system", "提醒", 700)) }
        assertTrue(conversations.reminderTarget("task-conv-1", "reminder:P1:3") === conversations.store(second))
    }

    @Test fun theSingleChatOfTheLayerOffIsNeverListedOrDeleted() {
        val store = Store(PersonalState(messages = listOf(user("m1", "你好", 5))))
        val single = PersonalConversations.single(store)
        assertEquals(listOf("main"), single.ids)
        assertTrue(single.store("main") === store)
        assertFalse(runCatching { single.startNew("main") }.isSuccess)
    }

    @Test fun searchFindsAConversationByWhatWasSaid() {
        val disk = Disk()
        disk.stores["main"] = Store(PersonalState(messages = listOf(user("m1", "血压最近偏高", 5))))
        val conversations = hub(Memory(), disk)
        val second = conversations.startNew("main")
        conversations.store(second).update { it.copy(messages = it.messages + user("n1", "挂号的事", 50)) }
        assertEquals(setOf("main"), conversations.matching("血压"))
        assertEquals(setOf(second), conversations.matching("挂号"))
    }
}
