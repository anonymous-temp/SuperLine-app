package com.superline.app

object Product {
    const val NAME = "Super-Line"
    const val ASSISTANT = "小茵"
    // Super-Line: GitHub releases install a different application.
    val UPSTREAM_UPDATES: Boolean get() = com.wangzan101.mika.BuildConfig.SUPERLINE_BASE_URL.isEmpty()
}
