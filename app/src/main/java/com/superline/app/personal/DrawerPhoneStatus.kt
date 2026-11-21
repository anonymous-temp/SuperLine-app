package com.superline.app.personal

import com.superline.core.personal.isPhoneInstruction
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.core.shell.AccessibilityList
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

internal fun drawerPhoneStatus(check: Prerequisites.Check, state: PersonalState): DrawerPhoneStatus {
    if (check.problems.any { it is Problem.SystemTooOld }) return DrawerPhoneStatus.Setup
    val accessibility = check.problems.filterIsInstance<Problem.Accessibility>().firstOrNull()?.state
    if (accessibility == AccessibilityState.EnabledNotRunning) return DrawerPhoneStatus.ReconnectAccessibility
    if (accessibility == AccessibilityState.Off) return DrawerPhoneStatus.EnableAccessibility
    if (check.phoneReady) return DrawerPhoneStatus.Available
    val latest = state.tasks.lastOrNull {
        isPhoneInstruction(it.goal) || "打开" in it.goal || "操作手机" in it.goal || "查手机" in it.goal
    }
    val receipt = latest?.let { task -> state.operations.lastOrNull { it.tool == "delegate_task" && it.taskId == task.id } }
    return if (receipt?.receipt?.stage == "handed_off") DrawerPhoneStatus.Available else DrawerPhoneStatus.AccessibilityReady
}
