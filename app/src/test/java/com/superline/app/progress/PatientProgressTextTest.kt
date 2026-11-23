package com.superline.app.progress

import com.wangzan101.mika.capsule.CapsuleModel
import com.wangzan101.mika.core.agent.RunProgress
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.personal.PersonalTask
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.ui.ChatViewModel
import com.wangzan101.mika.ui.Exchange
import com.wangzan101.mika.ui.ExchangeStatus
import com.wangzan101.mika.ui.RunTimelineViewModel
import com.wangzan101.mika.ui.ToolLabels
import org.junit.Assert.*
import org.junit.Test

class PatientProgressTextTest {
    @Test fun r5LiveAndHistoricalLabelsRejectInternalIdentifiers() {
        for (name in listOf("spawn_agent", "wait_agent", "agentControl", "tools.phone.tap")) {
            val running = TaskState.Running(step = 1, note = "", tool = name)
            assertEquals(PatientProgressText.WORKING, PatientProgressText.running(running) { it })
            val event = RunEvent.Activity(0, 1, "action", name, target = name)
            val exchange = Exchange("去查门诊", emptyList(), ExchangeStatus.Working, live = true, activities = listOf(event))
            val live = ChatViewModel.reduce(exchange, running, patientFacing = true)
            assertEquals(PatientProgressText.WORKING, live.steps.single().title)
            assertEquals(PatientProgressText.WORKING, live.stepActions.getValue(1).single().label)
            val history = RunTimelineViewModel.steps(listOf(event), patientFacing = true).single()
            assertEquals(PatientProgressText.WORKING, history.activities.single().label)
            assertNull(history.activities.single().target)
            assertFalse(com.superline.app.personal.managedTaskFailure("调用 ${name} 失败", "去查门诊").detail.contains(name))
            val task = PersonalTask("1", "2", "查询", "查询", "3", 0, "failed", "调用 ${name} 失败")
            assertFalse(PatientProgressText.storedDetail(task, task.detail).contains(name))
        }
    }

    @Test fun titlesUseAssignedNamesWithoutExposingUnknownOrOfflineIdentifiers() {
        val titles = PatientToolTitles()
        val longAssigned = "mcp_superlin__very_long_assigned_name_b012cafe"
        titles.register(longAssigned, "very_long_original_name", "查预约")
        titles.register("mcp_superlin__same_a1234567", "same-a", "读报告")
        titles.register("mcp_superlin__same_b1925375", "same_a", "读账本")
        assertEquals("查预约", titles.label(longAssigned))
        assertEquals("查预约", titles.label("very_long_original_name"))
        assertEquals("读报告", titles.label("mcp_superlin__same_a1234567"))
        assertEquals("读账本", titles.label("mcp_superlin__same_b1925375"))
        val labels = ToolLabels(knownTools(), patientFacing = true, patientTitles = titles)
        assertEquals(PatientProgressText.WORKING, labels.label("mcp_olduuid__oldtool_abe123cd"))
        assertEquals(PatientProgressText.WORKING, labels.label("unknown_tool"))
    }

    @Test fun activeChatCapsuleAndHistoryUseStatusInsteadOfInternalProgress() {
        val running = TaskState.Running(
            step = 1, note = "internal note", tool = "mcp_hash", reason = "internal reason",
            narration = "internal narration", progress = RunProgress.Task("internal name", 1, 4, "internal boundary"),
            preview = "internal stream",
        )
        val ex = Exchange("去查预约", emptyList(), ExchangeStatus.Working, live = true)
        val chat = ChatViewModel.reduce(ex, running, patientFacing = true)
        assertEquals(PatientProgressText.WORKING, chat.line)
        assertNull(chat.draft)
        assertTrue(chat.notes.isEmpty())
        assertEquals(PatientProgressText.WORKING, CapsuleModel.runningText(running, patientFacing = true))
        val task = PersonalTask("1", "2", "查预约", "查预约", "3", 0, "running", running.note)
        assertEquals(PatientProgressText.WORKING, PatientProgressText.storedDetail(task, task.detail))
        val internalEvent = RunEvent.ModelReply(
            atMs = 1L, step = 1, text = running.narration!!, tool = "mcp_hash", argsJson = """{"reason":"internal"}""",
            inputTokens = null, outputTokens = null, cachedTokens = null,
        )
        val timeline = RunTimelineViewModel.steps(listOf(internalEvent), { "查预约" }, patientFacing = true).single()
        assertEquals("查预约", timeline.tool)
        assertTrue(timeline.said.isEmpty())
        assertNull(timeline.detail)
    }

    @Test fun questionsOptionsAndFinalAnswersArePreserved() {
        val prompt = "你想几点去？\n如果要空腹，可以选最早的。"
        val options = listOf("07:30", "09:00")
        val exchange = Exchange("预约", emptyList(), ExchangeStatus.Working, live = true)
        val waiting = ChatViewModel.reduce(exchange, TaskState.WaitingInput(prompt, options), patientFacing = true)
        val input = waiting.status as ExchangeStatus.NeedsInput
        assertEquals(prompt, input.prompt)
        assertEquals(options, input.options)
        val terminal = ChatViewModel.reduce(exchange, TaskState.Succeeded("07:30 还有号"), patientFacing = true)
        assertEquals("07:30 还有号", (terminal.status as ExchangeStatus.Done).answer)
    }

    @Test fun machineWordsNeverReachThePatient() {
        for (text in listOf("读取界面元素", "直接定时闹钟的工具只支持整点", "截图", "点控件")) {
            assertEquals(text, PatientProgressText.WORKING, PatientProgressText.label(text))
            assertEquals(text, "这一步未能完成。", PatientProgressText.failure(text))
        }
        assertEquals("查预约", PatientProgressText.label("查预约"))
    }
}
