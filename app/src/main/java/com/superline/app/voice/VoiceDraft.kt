package com.superline.app.voice

/** A snapshot of the draft at microphone start. The active end of the selection is the insertion point. */
internal class VoiceDraft(text: String, cursor: Int) {
    private val before = text.substring(0, cursor.coerceIn(0, text.length))
    private val after = text.substring(before.length)

    fun withSpeech(spoken: String): String = before + spoken + after
    fun cursorAfter(spoken: String): Int = before.length + spoken.length
}
