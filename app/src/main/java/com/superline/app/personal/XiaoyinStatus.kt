package com.superline.app.personal

enum class XiaoyinStatus(val label: String) {
    Listening("在听"),
    Thinking("在想"),
    Working("在办"),
    Waiting("等你");

    companion object {
        /** [confirming] is a confirmation card the patient has to answer; it reads as waiting even while the turn is still busy. */
        fun resolve(waiting: Boolean, voice: Boolean, working: Boolean, busy: Boolean, confirming: Boolean = false): XiaoyinStatus? =
            when {
                waiting || confirming -> Waiting
                voice -> Listening
                working -> Working
                busy -> Thinking
                else -> null
            }
    }
}
