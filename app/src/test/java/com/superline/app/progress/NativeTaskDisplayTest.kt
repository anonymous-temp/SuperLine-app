package com.superline.app.progress

import com.superline.app.projectRoot
import com.wangzan101.mika.capsule.CapsuleModel
import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.chat.ui.ChatViewModel
import com.wangzan101.mika.chat.ui.Exchange
import com.wangzan101.mika.chat.ui.ExchangeStatus
import com.wangzan101.mika.task.ui.RunTimelineViewModel
import com.wangzan101.mika.task.ui.TaskReportViewModel
import com.wangzan101.mika.ui.ToolLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * R14: a task shows Mika's own execution process whether the medical layer is on or off. The display code has no mode
 * for the layer (see [taskDisplayCodeDoesNotReadTheMedicalLayer]), so what the other tests see is what both show.
 * The texts used here carry the words the removed patient display dropped ("控件", "界面元素", "工具", identifiers).
 */
class NativeTaskDisplayTest {
    @get:Rule val texts = ChineseTexts()

    private val labels = ToolLabels(knownTools(), serverTitles = PatientToolTitles())
    private val working = Exchange("帮我约明天上午的门诊", emptyList(), ExchangeStatus.Working, live = true)
    private val narration = "先点开预约挂号的控件，看看界面元素里有没有明天的号"
    private fun appLabel(name: String) = if (name == "com.tencent.mm") "微信" else name

    @Test fun aRunningTaskCarriesTheModelsNarrationDraftAndNotes() {
        val activities = listOf(
            RunEvent.Activity(0, 1, "observe", "phone_screenshot", effect = "save_path_required", failed = true),
            RunEvent.Activity(0, 2, "act", "phone_tap", target = "com.tencent.mm", effect = "done"),
        )
        val running = TaskState.Running(step = 2, note = "点预约挂号", tool = "phone_tap", reason = "点开预约入口",
            narration = narration, preview = "正在调用工具 tools.phone.tap 读取界面")
        val live = ChatViewModel.reduce(working.copy(activities = activities), running, ::appLabel, labels::label)

        assertEquals(ExchangeStatus.Working, live.status)
        assertEquals(narration, live.line)
        assertEquals("正在调用工具 tools.phone.tap 读取界面", live.draft)
        assertEquals(mapOf(2 to narration), live.notes)
        assertFalse(live.waitingForModel)
        // Both steps are listed: the failed look at the screen too, and the tap with its tool and where it tapped.
        assertEquals(listOf(1, 2), live.activities.map { it.step })
        assertEquals(listOf(1, 2), live.steps.map { it.step })
        assertEquals(labels.label("phone_screenshot"), live.steps[0].title)
        assertTrue(live.steps[0].subtitle.isNotEmpty())
        assertEquals("${labels.label("phone_tap")} · 微信", live.steps[1].title)
        assertEquals(narration, live.steps[1].text)
        val action = live.stepActions.getValue(2).single()
        assertEquals(labels.label("phone_tap"), action.label)
        assertEquals("微信", action.target)
        assertEquals("done", action.effect)
    }

    @Test fun notesOfEarlierStepsStayAndTheReasonIsUsedWhenTheModelWroteNoNarration() {
        val first = ChatViewModel.reduce(working, TaskState.Running(1, "", "phone_launch_app", narration = "打开微信"))
        val second = ChatViewModel.reduce(first, TaskState.Running(2, "", "phone_tap", reason = "调用 phone_tap 点控件"))
        assertEquals(mapOf(1 to "打开微信", 2 to "调用 phone_tap 点控件"), second.notes)
        assertEquals("调用 phone_tap 点控件", second.line)
        // Between calls the exchange waits for the model and shows the answer as it streams in.
        val thinking = ChatViewModel.reduce(second, TaskState.Running(3, "", preview = "明天上午还有"))
        assertTrue(thinking.waitingForModel)
        assertEquals("明天上午还有", thinking.draft)
        assertEquals(second.notes, thinking.notes)
    }

    @Test fun aFailedTaskShowsItsOwnReason() {
        val reason = "直接定时闹钟的工具只支持当天和每周重复。添加闹钟页的控件读不出来(phone_tap: element_not_found)。"
        val failed = ChatViewModel.reduce(working, TaskState.Failed(reason, FailKind.GaveUp))
        assertEquals(ExchangeStatus.Failed(reason), failed.status)
        assertEquals(reason, TaskService.describe(TaskState.Failed(reason, FailKind.GaveUp)).second)
    }

    @Test fun notificationAndCapsuleSayWhatTheTaskIsDoing() {
        val running = TaskState.Running(step = 3, note = "读取界面元素", tool = "phone_observe", narration = narration)
        assertEquals("第 3 步:读取界面元素", TaskService.describe(running).second)
        assertEquals(narration, CapsuleModel.runningText(running))
    }

    @Test fun aToolWithNoTitleShowsItsName() {
        val titles = PatientToolTitles()
        titles.register("mcp_superlin__appointments_b012cafe", "appointments", "查预约")
        // A server title never replaces a built-in tool's own label.
        titles.register("mcp_superlin__phone_tap_0a1b2c3d", "phone_tap", "代点")
        val withTitles = ToolLabels(knownTools(), serverTitles = titles)
        assertEquals("查预约", withTitles.label("mcp_superlin__appointments_b012cafe"))
        assertEquals("查预约", withTitles.label("appointments"))
        assertEquals("mcp_olduuid__oldtool_abe123cd", withTitles.label("mcp_olduuid__oldtool_abe123cd"))
        assertEquals("unknown_tool", withTitles.label("unknown_tool"))
        assertEquals("点击", withTitles.label("phone_tap"))
        // The same holds in a live exchange: the step is named by the tool, not by a blanket label.
        val event = RunEvent.Activity(0, 1, "act", "mcp_olduuid__oldtool_abe123cd", target = "tools.phone.tap")
        val live = ChatViewModel.reduce(working.copy(activities = listOf(event)), TaskState.Running(1, "", event.label), toolLabel = withTitles::label)
        assertEquals("mcp_olduuid__oldtool_abe123cd · tools.phone.tap", live.steps.single().title)
    }

    @Test fun theRunTimelineKeepsWhatTheModelSaidTheCallDetailAndTheTarget() {
        val reply = RunEvent.ModelReply(
            atMs = 1L, step = 1, text = narration, tool = "phone_tap", argsJson = """{"reason":"点开预约入口的控件"}""",
            inputTokens = null, outputTokens = null, cachedTokens = null,
        )
        val activity = RunEvent.Activity(2L, 1, "act", "phone_tap", target = "com.tencent.mm", effect = "done")
        val step = RunTimelineViewModel.steps(listOf(reply, activity), labels::label).single()
        assertEquals(narration, step.said)
        assertEquals(labels.label("phone_tap"), step.tool)
        assertEquals("点开预约入口的控件", step.detail)
        assertEquals("com.tencent.mm", step.activities.single().target)
        assertEquals(labels.label("phone_tap"), step.activities.single().label)
    }

    @Test fun playbackKeepsTheFailureOfAStep() {
        val result = """{"ok":false,"error":"r14_unlisted_code","message":"界面元素里没有这个控件"}"""
        val events = listOf(
            RunEvent.TaskPlayback(2L, 1, "phone_tap", "c1", beforeId = 7, afterId = null, succeeded = false),
            RunEvent.ToolResult(3L, 1, "phone_tap", result, changed = false, screenshotId = null, callId = "c1"),
        )
        val step = TaskReportViewModel.playbackSteps(events).single()
        assertEquals(RunTimelineViewModel.failureLabel(result), step.failure)
        assertTrue(step.failure.orEmpty(), "界面元素里没有这个控件" in step.failure.orEmpty())
    }

    /** With the layer on, a task goes through the same display code as with it off: none of it reads the layer. */
    @Test fun taskDisplayCodeDoesNotReadTheMedicalLayer() {
        val mika = projectRoot().resolve("app/src/main/java/com/wangzan101/mika")
        val display = listOf(
            "chat/ui/ChatViewModel.kt", "task/ui/RunTimelineViewModel.kt", "task/ui/RunTimelineScreen.kt", "task/ui/TaskPlaybackScreen.kt",
            "task/ui/TaskReportViewModel.kt", "browser/ui/BrowserPageAsk.kt", "ui/PersonalTaskLive.kt", "chat/ui/AgentPip.kt",
            "capsule/CapsuleModel.kt", "personal/PersonalSystemText.kt",
        )
        for (name in display) {
            val file = mika.resolve(name)
            assertTrue(name, file.isFile)
            assertFalse(name, "MedicalLayer" in file.readText())
        }
        val removed = listOf("patientFacing", "PatientProgressText", "PatientStepText", "patient_progress")
        val left = projectRoot().resolve("app/src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { file -> file.readText().let { text -> removed.any { it in text } } }.map { it.name }.toList()
        assertTrue(left.toString(), left.isEmpty())
    }
}
