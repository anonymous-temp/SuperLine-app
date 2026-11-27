package com.superline.app.personal

import com.wangzan101.mika.core.run.record.RunEvent
import org.junit.Assert.*
import org.junit.Test

/** FX6C: an interrupted phone task reports what it had done from its own run log. */
class Fx6cTaskReportTest {
    @Test fun anInterruptedTaskKeepsWhatItHadDone() {
        val label = mapOf("phone_set_timer" to "设计时器", "phone_launch_app" to "打开 App", "phone_observe" to "看屏幕")
            .let { names -> { tool: String -> names[tool] ?: tool } }
        // R6d: the timer was set in step 1, then the process died.
        val timer = interruptedTaskReport(listOf(
            RunEvent.Activity(1, 1, "act", "phone_set_timer", "时钟", "completed"),
            RunEvent.Activity(2, 2, "observe", "phone_observe", "时钟"),
        ), label)
        assertEquals("partial", timer.status)
        assertTrue(timer.text, "中途断了" in timer.text && "设计时器" in timer.text && "没接着做" in timer.text)
        // R6a: only looked and opened the app before dying; a failed step is not "done" either.
        val contact = interruptedTaskReport(listOf(
            RunEvent.Activity(1, 1, "act", "phone_launch_app", "通讯录"),
            RunEvent.Activity(2, 2, "observe", "phone_observe", "通讯录"),
            RunEvent.Activity(3, 3, "act", "phone_set_timer", "时钟", "error", failed = true),
        ), label)
        assertEquals("failed", contact.status)
        assertTrue(contact.text, "还没办成" in contact.text)
        assertEquals("failed", interruptedTaskReport(emptyList(), label).status)
        // A step whose tool has no title is not named in the sentence; the titled one beside it still is.
        val mixed = interruptedTaskReport(listOf(
            RunEvent.Activity(1, 1, "act", "mcp_olduuid__oldtool_abe123cd", effect = "completed"),
            RunEvent.Activity(2, 2, "act", "phone_set_timer", "时钟", "completed"),
        ), label)
        assertEquals("partial", mixed.status)
        assertTrue(mixed.text, "设计时器" in mixed.text && "mcp_" !in mixed.text)
        assertEquals("failed", interruptedTaskReport(listOf(
            RunEvent.Activity(1, 1, "act", "mcp_olduuid__oldtool_abe123cd", effect = "completed")), label).status)
    }
}
