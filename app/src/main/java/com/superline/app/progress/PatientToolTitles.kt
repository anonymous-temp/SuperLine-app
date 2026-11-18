package com.superline.app.progress

import java.util.concurrent.ConcurrentHashMap

/** The catalogue is populated only after the managed MCP connection assigns its actual model names. */
class PatientToolTitles {
    private val assigned = ConcurrentHashMap<String, String>()
    private val original = ConcurrentHashMap<String, String>()

    fun register(modelName: String, originalName: String, rawTitle: String?) {
        val title = rawTitle?.trim()?.takeIf { VALID_TITLE.matches(it) && !FORBIDDEN.containsMatchIn(it) }
        if (title != null) {
            assigned[modelName] = title
            original[originalName] = title
        } else {
            assigned.remove(modelName)
            original.remove(originalName)
        }
    }

    fun label(name: String): String? = assigned[name] ?: original[name]

    companion object {
        private val VALID_TITLE = Regex("(?=.*\\p{IsHan})[\\p{L}\\p{N} ·（）()、-]{1,24}")
        private val FORBIDDEN = Regex("(?i)mika|mingri|island|demo|[\u5c9b\u5cf6]|\u5c0f\u6ee1|\u6f14\u793a")
        val managed = PatientToolTitles()
    }
}
