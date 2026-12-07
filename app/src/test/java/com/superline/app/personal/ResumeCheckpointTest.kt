package com.superline.app.personal

import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.task.SteerState
import org.junit.Assert.*
import org.junit.Test

/** 1.0.14: 「从断点继续」 hands the new run a summary of where the last one stopped, never its whole transcript. */
class ResumeCheckpointTest {
    private val label = mapOf("phone_launch_app" to "打开 App", "phone_observe" to "看屏幕", "phone_tap" to "点一下")
        .let { names -> { tool: String -> names[tool] ?: tool } }

    @Test fun theCheckpointCarriesTheAccountTheReasonTheStepsAndWhatWasRead() {
        val events = listOf(
            RunEvent.Activity(1, 1, "act", "phone_launch_app", "com.example.hospital"),
            RunEvent.Activity(2, 2, "observe", "phone_observe", "com.example.hospital", title = "专家号源"),
            RunEvent.Observed(3, 2, "王医生 周三下午 有号\n李医生 周四上午 约满", kind = "read"),
            RunEvent.Activity(4, 3, "act", "phone_tap", "com.example.hospital", title = "李医生"),
            RunEvent.TaskEnded(5, "failed", "no_progress", "guard"),
        )
        val text = resumeCheckpoint("查一下呼吸科专家号", "我查到了王医生周三下午有号，李医生那页没打开。", events, label) {
            if (it == "com.example.hospital") "某医院" else it
        }
        assertTrue(text, text.startsWith("这是接着上一次没办完的那件事往下办"))
        assertTrue(text, "<last_account>\n我查到了王医生周三下午有号" in text)
        assertTrue(text, "<stop_reason>\nno_progress\n</stop_reason>" in text)
        assertTrue(text, "<request>\n查一下呼吸科专家号\n</request>" in text)
        assertTrue(text, "某医院" in text && "专家号源" in text && "李医生" in text)
        assertTrue(text, "王医生 周三下午 有号" in text)
        assertTrue(text, "已经做成的步骤不要重做" in text)
    }

    @Test fun aRunWithNoRecordStillGetsTheFraming() {
        val text = resumeCheckpoint("查号", null, emptyList(), label) { it }
        assertFalse(text, "<last_account>" in text || "<stop_reason>" in text)
        assertTrue(text, "<request>\n查号\n</request>" in text)
    }

    @Test fun theLineUnderPassedOnWordsFollowsTheirState() {
        assertEquals("已转给「查号源」，等它接上", passedOnText("查号源", SteerState.Pending))
        assertEquals("已转给「查号源」，它已收到", passedOnText("查号源", SteerState.Joined))
        assertEquals("已转给「查号源」，它没来得及用上", passedOnText("查号源", SteerState.Cancelled))
        assertEquals("已转给「查号源」", passedOnText("查号源", null))
    }
}
