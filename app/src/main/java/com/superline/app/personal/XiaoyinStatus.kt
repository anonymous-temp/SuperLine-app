package com.superline.app.personal

enum class XiaoyinStatus(val label: String) {
    Listening("在听"),
    Thinking("在想"),
    Working("在办"),
    Waiting("等你");

    companion object {
        fun resolve(waiting: Boolean, voice: Boolean, working: Boolean, busy: Boolean): XiaoyinStatus? =
            when {
                waiting -> Waiting
                voice -> Listening
                working -> Working
                busy -> Thinking
                else -> null
            }
    }
}
