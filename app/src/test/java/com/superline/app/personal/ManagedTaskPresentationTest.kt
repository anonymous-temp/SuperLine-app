package com.superline.app.personal

import com.superline.core.personal.legacyTaskTitle
import com.superline.core.personal.managedTaskTitle
import org.junit.Assert.*
import org.junit.Test

class ManagedTaskPresentationTest {
    private val goal = "在用户手机上打开设置，进入关于手机并查看当前安卓版本"

    @Test fun delegatedTitleUsesPublicLabelAndRecoversLegacyInstruction() {
        assertEquals("查看安卓版本", managedTaskTitle("查看安卓版本", goal))
        assertEquals("查看安卓版本", managedTaskTitle(goal, goal))
        assertTrue(legacyTaskTitle(goal.take(50), goal))
        assertFalse(legacyTaskTitle("系统信息", goal))
    }

    @Test fun onlyThePhoneSetupFailureGetsThePointerLine() {
        for (reason in listOf("手机操作还没准备好。", "phone_unavailable", "无障碍服务没有打开", "手机助手已停止，没法继续。",
            "Phone control is not ready", "the accessibility service is off")) {
            assertEquals(reason, PHONE_SETUP_POINTER, phoneSetupPointer(reason))
        }
        assertTrue("设置手机操作" in PHONE_SETUP_POINTER && '\n' !in PHONE_SETUP_POINTER)
        // Every other reason is shown as the task wrote it, with nothing added.
        for (reason in listOf("连接中断", "连续 3 次没有读到新数据,任务已停止。", "已安全停止(read_loop):页面没有变化。",
            "已达到 60 步上限,任务没有完成。", "添加闹钟页的控件读不出来，没法替你点。", "")) {
            assertNull(reason, phoneSetupPointer(reason))
        }
    }
}
