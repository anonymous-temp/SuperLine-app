package com.superline.app.pip

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * What the small window and the chat under it tell each other, in pixels. The window lies over the message list, so it
 * says how much room the list must leave at its end; the chat says how tall its header and composer really are.
 */
@Stable
internal class PipClearance {
    /** The room the list leaves after its last message; 0 while no window rests over it. */
    var reserve by mutableIntStateOf(0)

    /** The measured height of the chat's header below the status bar, and of its composer with the system insets. */
    var header by mutableIntStateOf(0)
    var composer by mutableIntStateOf(0)
}

/**
 * The room for a window of [windowHeight] resting [margin] above the composer. It never takes the whole list: at least
 * [minimumList] stays for messages on a very short screen (a split window, or the keyboard open).
 */
internal fun pipFootprint(
    windowHeight: Float, margin: Float, areaHeight: Float, topInset: Float, bottomInset: Float, minimumList: Float,
): Int {
    if (windowHeight <= 0f) return 0
    val most = (areaHeight - topInset - bottomInset - minimumList).coerceAtLeast(0f)
    return (windowHeight + margin).coerceAtMost(most).toInt()
}
