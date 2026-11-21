package com.superline.app.personal

import com.superline.core.personal.isPhoneInstruction
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.Problem

enum class DrawerPhoneStatus { Available, EnableAccessibility, Setup, AccessibilityReady }

internal fun drawerPhoneStatus(check: Prerequisites.Check, state: PersonalState): DrawerPhoneStatus {
    if (check.problems.any { it is Problem.SystemTooOld }) return DrawerPhoneStatus.Setup
    if (check.problems.any { it is Problem.Accessibility }) return DrawerPhoneStatus.EnableAccessibility
    if (check.phoneReady) return DrawerPhoneStatus.Available
    val latest = state.tasks.lastOrNull {
        isPhoneInstruction(it.goal) || "打开" in it.goal || "操作手机" in it.goal || "查手机" in it.goal
    }
    val receipt = latest?.let { task -> state.operations.lastOrNull { it.tool == "delegate_task" && it.taskId == task.id } }
    return if (receipt?.receipt?.stage == "handed_off") DrawerPhoneStatus.Available else DrawerPhoneStatus.AccessibilityReady
}
