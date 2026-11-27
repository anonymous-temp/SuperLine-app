package com.wangzan101.mika.ui

import com.wangzan101.mika.chat.ui.ChatUi
import com.wangzan101.mika.chat.ui.ChatViewModel
import com.wangzan101.mika.chat.ui.Exchange
import com.wangzan101.mika.chat.ui.ExchangeStatus
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.personal.PersonalTask
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.i18n.ChineseTexts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PersonalTaskLiveTest {
    @get:Rule val texts = ChineseTexts()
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

    /** As in a task chat: steps while the task works; once the model writes its answer, the answer as it grows. */
    @Test fun theLiveAnswerTakesTheStepsPlaceWhileTheModelWritesIt() {
        val stepping = ChatViewModel.reduce(working(), TaskState.Running(2, "", "phone_tap", narration = "点保存"))
        assertEquals(LiveTaskParts(steps = true, draft = null), liveTaskParts(stepping))
        val answering = ChatViewModel.reduce(stepping, TaskState.Running(3, "", preview = "王医生的电话已经存"))
        assertEquals(LiveTaskParts(steps = false, draft = "王医生的电话已经存"), liveTaskParts(answering))
        val asking = ChatViewModel.reduce(answering, TaskState.WaitingInput("存到哪个账户？", listOf("手机", "SIM 卡")))
        assertEquals(LiveTaskParts(steps = true, draft = null), liveTaskParts(asking))
    }

    /** R14: a task that starts late (queued, screen locked) is still attached to; R13 stopped looking after 30 seconds. */
    @Test fun aTaskThatStartsLateIsStillFollowed() = runBlocking {
        var polls = 0
        var attached = 0
        assertTrue(followWhenRunning("c-a", shown = { "c-a" }, running = { polls >= 45 }, attach = { attached++ }, pause = { polls++ }))
        assertEquals(45, polls)
        assertEquals(1, attached)
        // Already running: attach at once.
        assertTrue(followWhenRunning("c-a", { "c-a" }, { true }, { attached++ }, { polls++ }))
        assertEquals(45, polls)
        assertEquals(2, attached)
        // The chat model moved to another conversation: stop without attaching.
        var shown = "c-a"
        assertFalse(followWhenRunning("c-a", { shown }, { false }, { attached++ }, { shown = "c-other" }))
        assertFalse(followWhenRunning("c-a", { "c-other" }, { true }, { attached++ }, {}))
        assertEquals(2, attached)
    }

    /** The steps shown in superline's chat are the followed exchange's own: every step, a failed look at the screen included. */
    @Test fun theLiveStepsAreTheTaskChatsOwnSteps() {
        val running = TaskState.Running(step = 3, note = "", tool = "phone_tap", narration = "再点一次保存")
        val events = listOf(
            RunEvent.Activity(0, 1, "observe", "phone_screenshot", effect = "save_path_required", failed = true),
            RunEvent.Activity(0, 2, "act", "phone_tap", effect = "done"),
            RunEvent.Activity(0, 3, "act", "phone_system_command", effect = "failed", failed = true),
        )
        val followed = ChatViewModel.reduce(working().copy(activities = events), running)
        val shown = liveExchange(ChatUi(conversationId = "c-a", exchanges = listOf(followed)), task("a", "running"))
        assertEquals(followed, shown)
        assertEquals(listOf(1, 2, 3), shown?.steps?.map { it.step })
        assertEquals("再点一次保存", shown?.line)
        assertEquals("再点一次保存", shown?.steps?.last()?.text)
    }
}
