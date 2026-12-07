package com.wangzan101.mika.cap.phone.a11y

/**
 * superline: Why an input has nothing to act on. An app that quit leaves Mika's screen empty, and a plain
 * "action_failed" made the model press back again and again instead of reopening it.
 */
internal object ScreenGone {
    const val NO_APP = "no_app_open"
    const val APP_CLOSED = "app_closed"
    const val APP_ON_USER_SCREEN = "app_on_user_screen"

    /**
     * Null while Mika's screen shows a task or a window. [targetTask] is the task of the app in use (null: none opened,
     * -1: it never reached the front); [onUserScreen] asks whether that task now sits on the user's screen.
     */
    fun reason(topTask: Int, hasWindow: () -> Boolean, targetTask: Int?, onUserScreen: (Int) -> Boolean): String? = when {
        topTask >= 0 || hasWindow() -> null
        targetTask == null -> NO_APP
        targetTask >= 0 && onUserScreen(targetTask) -> APP_ON_USER_SCREEN
        else -> APP_CLOSED
    }
}
