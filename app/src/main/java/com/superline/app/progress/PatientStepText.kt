package com.superline.app.progress

/** Plain-word step display for the patient task timeline; developer metrics stay under "more details". */
object PatientStepText {
    const val DONE = "好了"
    const val FAILED = "没成"

    private val packageId = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+){1,}""")

    /** Maps a raw step result to the three words a patient sees; unknown results pass through unchanged. */
    fun result(raw: String?, failed: Boolean, effective: Boolean): String? = when {
        raw == null -> null
        failed -> FAILED
        effective -> DONE
        else -> raw
    }

    /** Hides app package names (for example com.android.deskclock) from the default step line. */
    fun target(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() && !packageId.matches(it) }
}
