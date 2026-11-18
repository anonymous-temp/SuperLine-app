package com.superline.app.personal

enum class XiaoyinStatus(val label: String) {
    Listening("在听"),
    Thinking("在想"),
    Working("在办"),
    Waiting("等你"),
    Done("办好了"),
    Failed("没办完，请查看任务详情");

    companion object {
        fun resolve(waiting: Boolean, voice: Boolean, working: Boolean, busy: Boolean, terminal: String?): XiaoyinStatus =
            when {
                waiting -> Waiting
                voice -> Listening
                working -> Working
                busy -> Thinking
                terminal == "completed" -> Done
                terminal == "failed" || terminal == "partial" -> Failed
                else -> Listening
            }
    }
}
