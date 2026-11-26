package com.superline.core.personal

import com.superline.core.mcp.safeConfirmationText

/**
 * The public title of a delegated task is the short title the model wrote in its delegate_task call. Code checks only
 * its shape (one line, at most 24 characters, no trailing sentence mark); it never reads what the words say. A title
 * of another shape shows a neutral label instead.
 */
fun managedTaskTitle(title: String): String {
    val candidate = safeConfirmationText(title).trim().trim('。', '！', '？', '.', '!', '?')
    return if (candidate.isNotBlank() && candidate.length <= 24 && '\n' !in candidate && '\r' !in candidate) candidate
        else "在办的事"
}

fun legacyTaskTitle(title: String, goal: String): Boolean =
    title == safeConfirmationText(goal).trim() || title == safeConfirmationText(goal.take(50)).trim()
