package com.superline.app.personal

import com.superline.core.personal.legacyTaskTitle
import com.superline.core.personal.managedTaskTitle
import org.junit.Assert.*
import org.junit.Test

class ManagedTaskPresentationTest {
    private val goal = "在用户手机上打开设置，进入关于手机并查看当前安卓版本"

    // R18: the title is the model's own short title; code checks its shape and never reads what it says.
    @Test fun theModelsShortTitleIsShownAndOnlyItsShapeIsChecked() {
        assertEquals("查看安卓版本", managedTaskTitle("查看安卓版本。"))
        assertEquals("在手机上看安卓版本", managedTaskTitle("在手机上看安卓版本"))
        assertEquals("在办的事", managedTaskTitle(goal))
        assertEquals("在办的事", managedTaskTitle("两行\n标题"))
        assertEquals("在办的事", managedTaskTitle(" "))
        assertTrue(legacyTaskTitle(goal.take(50), goal))
        assertFalse(legacyTaskTitle("系统信息", goal))
    }
}
