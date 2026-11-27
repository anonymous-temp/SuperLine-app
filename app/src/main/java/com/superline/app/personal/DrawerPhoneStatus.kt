package com.superline.app.personal

import com.wangzan101.mika.core.device.shell.AccessibilityList
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.Problem

enum class DrawerPhoneStatus { Available, EnableAccessibility, ReconnectAccessibility, Setup, AccessibilityReady }

/** Android reports bound components separately from the user's persisted enabled list. */
internal fun accessibilityServiceState(
    component: String, connected: Boolean, bound: List<String>, enabled: String?,
): AccessibilityState = when {
    connected || bound.any { AccessibilityList.contains(it, component) } -> AccessibilityState.On
    AccessibilityList.contains(enabled, component) -> AccessibilityState.EnabledNotRunning
    else -> AccessibilityState.Off
}

/** The drawer line follows the phone's own state: the system version, the accessibility service and the phone helper. */
internal fun drawerPhoneStatus(check: Prerequisites.Check): DrawerPhoneStatus {
    if (check.problems.any { it is Problem.SystemTooOld }) return DrawerPhoneStatus.Setup
    val accessibility = check.problems.filterIsInstance<Problem.Accessibility>().firstOrNull()?.state
    if (accessibility == AccessibilityState.EnabledNotRunning) return DrawerPhoneStatus.ReconnectAccessibility
    if (accessibility == AccessibilityState.Off) return DrawerPhoneStatus.EnableAccessibility
    return if (check.phoneReady) DrawerPhoneStatus.Available else DrawerPhoneStatus.AccessibilityReady
}
