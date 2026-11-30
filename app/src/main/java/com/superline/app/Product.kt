package com.superline.app

object Product {
    const val NAME = "SuperLine"
    const val ASSISTANT = NAME
    private val managedBuild = com.wangzan101.mika.BuildConfig.SUPERLINE_BASE_URL.isNotEmpty()
    internal val installedName: String get() = if (managedBuild) NAME else "Mika"
    internal val installedAssistant: String get() = if (managedBuild) ASSISTANT else "Mika"

    private val legacyBrand = Regex("(?<![A-Za-z0-9_./])Mika(?![A-Za-z0-9_/-])|米卡|小茵|(?i:Super-Line)")
    private val legacyExport = Regex("(Pictures|Movies|Download|Music)/Mika(?=\\b)")

    /** Branding for app-authored copy. Lowercase shell commands, package names and API identifiers keep their spelling. */
    internal fun managedCopy(text: String): String =
        legacyBrand.replace(legacyExport.replace(text) { "${it.groupValues[1]}/$NAME" }, NAME)

    // superline: GitHub releases install a different application.
    val UPSTREAM_UPDATES: Boolean get() = !managedBuild

    /** superline: Mika's promotion cards on the empty chat are off in every build, provisioned or not. */
    const val UPSTREAM_PROMOS = false
}
