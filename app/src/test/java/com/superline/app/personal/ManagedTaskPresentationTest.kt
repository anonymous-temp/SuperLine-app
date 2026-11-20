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

    @Test fun phoneSetupFailureShowsActionableCopyWithoutTheInstruction() {
        val failure = managedTaskFailure("$goal\n手机操作还没准备好：请在设置手机操作。", goal)
        assertTrue(failure.summary.startsWith("没办成：手机操作暂时不可用"))
        assertTrue(failure.detail.contains("无障碍服务"))
        assertFalse((failure.summary + failure.detail).contains(goal))
        assertEquals("连接中断", managedTaskFailure("任务：$goal\n连接中断", goal).detail)
    }
}
