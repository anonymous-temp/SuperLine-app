package com.superline.core.personal

import com.superline.core.mcp.safeConfirmationText

private val phoneInstruction = Regex(
    """(?:在|用|通过)(?:用户的?|你(?:的)?|本机)?手机上?|(?:on|using) (?:the |your |the user's )?(?:phone|device)""",
    RegexOption.IGNORE_CASE,
)

fun managedTaskTitle(title: String, goal: String): String {
    val candidate = safeConfirmationText(title).trim().trim('。', '！', '？', '.', '!', '?')
    if (candidate.isNotBlank() && candidate.length <= 24 && '\n' !in candidate && '\r' !in candidate &&
        !phoneInstruction.containsMatchIn(candidate)
    ) return candidate
    if (Regex("""安卓|android""", RegexOption.IGNORE_CASE).containsMatchIn(goal) && "版本" in goal) return "查看安卓版本"
    return if (phoneInstruction.containsMatchIn(goal)) "在手机上办事" else "在办的事"
}

fun legacyTaskTitle(title: String, goal: String): Boolean =
    title == safeConfirmationText(goal).trim() || title == safeConfirmationText(goal.take(50)).trim()

fun isPhoneInstruction(text: String) = phoneInstruction.containsMatchIn(text)

fun requiresPhoneAccess(goal: String) =
    !PatientActions.browserTask(goal) && (isPhoneInstruction(goal) || PatientActions.explicitTask(goal) || "打开" in goal || "操作手机" in goal || "查手机" in goal)
