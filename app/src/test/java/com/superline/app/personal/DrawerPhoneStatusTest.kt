package com.superline.app.personal

import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.settings.Problem
import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerPhoneStatusTest {
    private val component = "com.superline.app.dev/com.wangzan101.mika.a11y.MikaAccessibilityService"
    private val other = "com.wangzan101.mika/.a11y.MikaAccessibilityService"

    private fun drawer(shell: BuiltinShellStatus, local: Boolean, bound: List<String>, setting: String?): DrawerPhoneStatus {
        val accessibility = accessibilityServiceState(component, local, bound, setting)
        val status = SystemStatus(34, shell, accessibility, notificationsAllowed = true)
        return drawerPhoneStatus(Prerequisites.check(status, true))
    }

    @Test fun theDrawerFollowsTheAccessibilityServiceAndThePhoneHelper() {
        val enabled = "$other:$component"
        // Bound by the system or connected in this process, with the helper running: the phone can be operated.
        assertEquals(DrawerPhoneStatus.Available, drawer(BuiltinShellStatus.Running, false, listOf(component), enabled))
        assertEquals(DrawerPhoneStatus.Available, drawer(BuiltinShellStatus.Running, true, emptyList(), null))
        // The service is on but the helper is not running: phone operation still needs setting up.
        assertEquals(DrawerPhoneStatus.AccessibilityReady, drawer(BuiltinShellStatus.NotPaired, true, emptyList(), null))
        assertEquals(DrawerPhoneStatus.ReconnectAccessibility, drawer(BuiltinShellStatus.Running, false, listOf(other), enabled))
        assertEquals(DrawerPhoneStatus.EnableAccessibility, drawer(BuiltinShellStatus.Running, false, listOf(other), other))
        val upstream = "com.wangzan101.mika/com.wangzan101.mika.a11y.MikaAccessibilityService"
        assertEquals(AccessibilityState.On, accessibilityServiceState(upstream, false, listOf(other), other))
    }

    @Test fun anEarlierPhoneTaskDoesNotStandInForThePhoneState() {
        val helper = Prerequisites.Check(listOf(Problem.PhoneHelper(BuiltinShellStatus.NotPaired)))
        assertEquals(DrawerPhoneStatus.AccessibilityReady, drawerPhoneStatus(helper))
        val off = Prerequisites.Check(helper.problems + Problem.Accessibility(AccessibilityState.Off))
        assertEquals(DrawerPhoneStatus.EnableAccessibility, drawerPhoneStatus(off))
        assertEquals(DrawerPhoneStatus.Setup, drawerPhoneStatus(Prerequisites.Check(listOf(Problem.SystemTooOld))))
        assertEquals(DrawerPhoneStatus.Available, drawerPhoneStatus(Prerequisites.Check(emptyList())))
    }
}
