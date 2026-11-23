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
    !PatientActions.browserTask(goal) && !PatientActions.webLookup(goal) && (isPhoneInstruction(goal) || PatientActions.directTask(goal) ||
        "打开" in goal || "操作手机" in goal || "查手机" in goal)

// Super-Line: A web answer names the full address of the page it came from and never guesses.
private const val webCitation = "\n回答时写明出处网页的完整网址（从 http 开头，不要省略成“…/页面”）；没查到就直说没查到，不要猜。"

/** The goal handed to the background task. The stored goal stays the patient's own words. */
fun managedTaskGoal(goal: String) =
    if ((PatientActions.browserTask(goal) || PatientActions.webLookup(goal)) && webCitation !in goal) goal + webCitation else goal
