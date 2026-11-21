package com.superline.app.personal

import com.superline.core.personal.ActionReceipt
import com.superline.core.personal.PersonalOperation
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.core.personal.PersonalTask
import com.wangzan101.mika.core.shell.BuiltinShellStatus
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.settings.Problem
import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerPhoneStatusTest {
    @Test fun t11DevServiceBindingAndAcceptedPhoneTaskReachDrawerDespiteSkippedSetup() {
        val component = "com.superline.app.dev/com.wangzan101.mika.a11y.MikaAccessibilityService"
        val other = "com.wangzan101.mika/.a11y.MikaAccessibilityService"
        val enabled = "$other:$component"
        val task = PersonalTask("task", "c", "查看附近药店", "打开美团看看附近药店", "u", 1)
        val receipt = PersonalOperation("patient", "u", 0, "delegate_task", "fp", "req", "call",
            ActionReceipt("handed_off", task.id), task.id)
        val state = PersonalState(tasks = listOf(task), operations = listOf(receipt))
        fun drawer(local: Boolean, bound: List<String>, setting: String?): DrawerPhoneStatus {
            val accessibility = accessibilityServiceState(component, local, bound, setting)
            val status = SystemStatus(34, BuiltinShellStatus.NotPaired, accessibility, notificationsAllowed = true)
            return drawerPhoneStatus(Prerequisites.check(status, true), state)
        }
        assertEquals(DrawerPhoneStatus.Available, drawer(false, listOf(component), enabled))
        assertEquals(DrawerPhoneStatus.Available, drawer(true, emptyList(), null))
        assertEquals(DrawerPhoneStatus.ReconnectAccessibility, drawer(false, listOf(other), enabled))
        assertEquals(DrawerPhoneStatus.EnableAccessibility, drawer(false, listOf(other), other))
        val upstream = "com.wangzan101.mika/com.wangzan101.mika.a11y.MikaAccessibilityService"
        assertEquals(AccessibilityState.On, accessibilityServiceState(upstream, false, listOf(other), other))
    }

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
