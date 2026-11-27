package com.superline.app

object Product {
    const val NAME = "Super-Line"
    const val ASSISTANT = "小茵"
    private val managedBuild = com.wangzan101.mika.BuildConfig.SUPERLINE_BASE_URL.isNotEmpty()
    internal val installedName: String get() = if (managedBuild) NAME else "Mika"
    internal val installedAssistant: String get() = if (managedBuild) ASSISTANT else "Mika"

    // Super-Line: GitHub releases install a different application.
    val UPSTREAM_UPDATES: Boolean get() = !managedBuild
}
