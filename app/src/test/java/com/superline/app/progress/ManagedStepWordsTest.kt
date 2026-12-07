package com.superline.app.progress

import com.wangzan101.mika.chat.ui.ChatCopy
import com.wangzan101.mika.chat.ui.StepAction
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.task.ui.RunTimelineViewModel
import com.wangzan101.mika.ui.ToolLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The patient build's words for steps: a plain reason for a failure, no codes, English or developer values. */
class ManagedStepWordsTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun aFailureCarriesItsReasonAndAnUnknownCodeStaysPlain() {
        assertEquals("没成功：手机没能完成这个动作", ChatCopy.effectLabel("action_failed", managed = true))
        assertEquals("没成功：这个 App 已经退出了，要重新打开", ManagedStepWords.failureLine("app_left_display"))
        assertEquals("这一步没成功", ChatCopy.effectLabel("some_new_code", managed = true))
        assertEquals("这一步没成功", ManagedStepWords.failureLine(null))
        // A write turned down by rule keeps its own words, and the upstream build keeps its short label.
        assertEquals(ChatCopy.declinedLabel("sensitive"), ChatCopy.effectLabel("sensitive", managed = true))
        assertEquals("没成功", ChatCopy.effectLabel("action_failed", managed = false))
    }

    @Test fun everySentenceIsChinese() {
        val codes = listOf("ref_expired", "image_failed", "video_server_error", "transcribe_refused", "volume_dnd", "timeout")
        for (code in codes) {
            val reason = ManagedStepWords.reason(code).orEmpty()
            assertTrue("$code: $reason", reason.isNotEmpty() && "_" !in reason)
        }
    }

    @Test fun theRunPageSaysDirectionsKeysAndFailuresInChinese() {
        fun reply(step: Int, tool: String, args: String) = RunEvent.ModelReply(
            atMs = 1L, step = step, text = "", tool = tool, argsJson = args, inputTokens = null, outputTokens = null, cachedTokens = null,
        )
        val labels = ToolLabels(knownTools(), serverTitles = PatientToolTitles(), managed = true)
        val steps = RunTimelineViewModel.steps(
            listOf(
                reply(1, "phone_scroll", """{"direction":"up"}"""),
                reply(2, "phone_press_key", """{"key":"KEYCODE_ENTER"}"""),
                reply(3, "phone_tap", """{"ref":"@e40"}"""),
                RunEvent.ToolResult(3L, 3, "phone_tap", """{"ok":false,"error":"action_failed","message":"boom"}""",
                    changed = false, screenshotId = null),
            ),
            labels::label, managed = true,
        )
        assertEquals(listOf("向上", "确定", null), steps.map { it.detail })
        assertEquals("没成功：手机没能完成这个动作", steps[2].result)
        assertTrue(steps[2].failed)
        assertEquals("""没成功：手机没能完成这个动作""",
            RunTimelineViewModel.failureLabel("""{"ok":false,"error":"action_failed","message":"boom"}""", managed = true))
    }

    @Test fun aToolWithoutALabelIsNeverShownByItsName() {
        val managed = ToolLabels(knownTools(), serverTitles = PatientToolTitles(), managed = true)
        assertEquals("在屏幕上找", managed.label("phone_find_visually"))
        assertEquals(ManagedStepWords.SOME_STEP, managed.label("a_tool_added_later"))
        assertEquals("a_tool_added_later", ToolLabels(knownTools(), serverTitles = PatientToolTitles(), managed = false).label("a_tool_added_later"))
    }

    @Test fun targetsThatAreOnlyMachineValuesAreNotShown() {
        assertEquals("微信", ManagedStepWords.target("微信"))
        assertEquals("example.com", ManagedStepWords.target("https://www.example.com/a?b=1"))
        assertEquals(null, ManagedStepWords.target("com.tencent.mm"))
        assertEquals(null, ManagedStepWords.target("/data/user/0/files/a.txt"))
        assertEquals("点击", ChatCopy.actionLine(StepAction("点击", "com.tencent.mm", null, failed = false), managed = true))
    }
}
