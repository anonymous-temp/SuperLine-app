package com.superline.app

object Product {
    const val NAME = "superline"
    const val ASSISTANT = "superline"
    private val managedBuild = com.wangzan101.mika.BuildConfig.SUPERLINE_BASE_URL.isNotEmpty()
    internal val installedName: String get() = if (managedBuild) NAME else "Mika"
    internal val installedAssistant: String get() = if (managedBuild) ASSISTANT else "Mika"

    // superline: GitHub releases install a different application.
    val UPSTREAM_UPDATES: Boolean get() = !managedBuild
}
