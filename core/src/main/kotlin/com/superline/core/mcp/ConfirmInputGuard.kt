package com.superline.core.mcp

/** Process-wide state for automation paths that do not have a task's approval context. */
object ConfirmInputGuard {
    @Volatile var showing: Boolean = false
}
