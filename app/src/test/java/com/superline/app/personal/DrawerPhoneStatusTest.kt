package com.superline.app.personal

import com.superline.core.personal.ActionReceipt
import com.superline.core.personal.PersonalOperation
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.core.personal.PersonalTask
import com.wangzan101.mika.core.shell.BuiltinShellStatus
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.Problem
import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerPhoneStatusTest {
    @Test fun t10AccessibilityAndLastPhoneAcceptanceDriveDrawer() {
        val task = PersonalTask("task", "c", "查看附近药店", "打开美团看看附近药店", "u", 1)
        val op = PersonalOperation("patient", "u", 0, "delegate_task", "fp", "req", "call",
            ActionReceipt("handed_off", task.id), task.id)
        val state = PersonalState(tasks = listOf(task), operations = listOf(op))
        val helper = Prerequisites.Check(listOf(Problem.PhoneHelper(BuiltinShellStatus.NotPaired)))
        assertEquals(DrawerPhoneStatus.Available, drawerPhoneStatus(helper, state))
        assertEquals(DrawerPhoneStatus.AccessibilityReady, drawerPhoneStatus(helper, state.copy(operations = emptyList())))
        val off = Prerequisites.Check(helper.problems + Problem.Accessibility(AccessibilityState.Off))
        assertEquals(DrawerPhoneStatus.EnableAccessibility, drawerPhoneStatus(off, state))
    }
}
