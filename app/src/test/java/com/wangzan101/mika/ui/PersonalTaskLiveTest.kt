package com.wangzan101.mika.ui

import com.wangzan101.mika.core.personal.PersonalTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PersonalTaskLiveTest {
    private fun task(id: String, status: String) = PersonalTask(id, "c-$id", "存联系人", "把王医生的电话存进通讯录", "m-$id", 0L, status)
    private fun working() = Exchange("把王医生的电话存进通讯录", emptyList(), ExchangeStatus.Working, live = true)

    @Test fun theLatestRunningTaskIsShown() {
        val tasks = listOf(task("a", "running"), task("b", "completed"), task("c", "queued"))
        assertEquals("c", liveDelegatedTask(tasks)?.id)
        assertNull(liveDelegatedTask(listOf(task("a", "failed"), task("b", "cancelled"))))
    }

    @Test fun stepsShowOnlyForTheFollowedRunningTask() {
        val running = task("a", "running")
        val ui = ChatUi(conversationId = "c-a", exchanges = listOf(working()))
        assertEquals(working(), liveExchange(ui, running))
        assertNull(liveExchange(ui.copy(conversationId = "c-other"), running))
        assertNull(liveExchange(ui, task("a", "completed")))
        val done = ui.copy(exchanges = listOf(working().copy(status = ExchangeStatus.Done("存好了", null))))
        assertNull(liveExchange(done, running))
        assertNull(liveExchange(ui.copy(exchanges = listOf(working().copy(live = false))), running))
    }
}
