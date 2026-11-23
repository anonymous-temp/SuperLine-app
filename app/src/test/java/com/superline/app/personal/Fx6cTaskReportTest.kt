package com.superline.app.personal

import com.wangzan101.mika.core.record.RunEvent
import org.junit.Assert.*
import org.junit.Test

/** FX6C: a failed or interrupted phone task says why and what next in the bubble itself. */
class Fx6cTaskReportTest {
    private val goal = "帮我在手机时钟里定一个12月1日早上6点50的闹钟，标签写抽血"
    private val runtime = Regex("工具|接口|模型|Token|数据|守卫|控件|read_loop|phone_|com\\.")

    private fun assertPlain(text: String) = assertFalse(text, runtime.containsMatchIn(text))

    @Test fun theBubbleSaysWhyAndWhatNextInsteadOfOnlyNotDone() {
        // DV 231: the reason was only behind "查看详情".
        val alarm = managedTaskFailure("直接定时闹钟的工具只支持当天和每周重复，不支持指定 12 月 1 日。添加闹钟页的控件读不出来，没法替你点。" +
            "你可以自己在这一页把时间改成 6:50，标签写抽血，再点保存。", goal)
        assertEquals("没办成：添加闹钟页的按钮读不出来，没法替你点。你可以自己在这一页把时间改成 6:50，标签写抽血，再点保存。", alarm.summary)
        assertPlain(alarm.summary + alarm.detail)

        // DV 113/115: the reread guard; R6a/R6b: the process died; and the other stop rules.
        val cases = mapOf(
            "连续 3 次没有读到新数据,任务已停止。" to "同一页看了好几遍",
            "已安全停止(read_loop):页面没有变化,反复读也读不出要找的内容。" to "同一页看了好几遍",
            "已安全停止(no_progress):操作多次后画面一直没有变化。" to "页面一直没变化",
            "已达到 60 步上限,任务没有完成。" to "试了很多步",
            "任务中断了，可以重新发起。" to "中途断了",
            "连接模型服务失败,重试后仍然不通。请检查网络和 Base URL。" to "连不上",
            "设置里没有找到亮度选项。" to "设置里没有找到亮度选项",
        )
        for ((reason, why) in cases) {
            val failure = managedTaskFailure(reason, goal)
            assertTrue("$reason -> ${failure.summary}", failure.summary.startsWith("没办成：") && why in failure.summary)
            assertTrue("$reason -> ${failure.summary}", Regex("你可以|再试|再跟我说|换个说法|说得再具体").containsMatchIn(failure.summary))
            assertNotEquals("没办成，等会儿再试试。", failure.summary)
            assertPlain(failure.summary)
        }
        // Nothing more to show: no "查看详情" that repeats the bubble.
        assertFalse(managedTaskFailure("连续 3 次没有读到新数据,任务已停止。", goal).hasMoreDetail)
        val blank = managedTaskFailure("", goal)
        assertTrue(blank.summary, blank.summary.startsWith("没办成") && "再试" in blank.summary)
    }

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
        val bubble = managedTaskFailure(contact.text, goal)
        assertEquals("没办成：手机助手中途断了。再跟我说一次就重新办。", bubble.summary)
        assertFalse(bubble.hasMoreDetail)
        assertEquals("failed", interruptedTaskReport(emptyList(), label).status)
    }
}
