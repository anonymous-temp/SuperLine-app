package com.wangzan101.mika.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenGoneTest {
    private fun reason(topTask: Int = -1, window: Boolean = false, target: Int? = 7, moved: Boolean = false) =
        ScreenGone.reason(topTask, { window }, target) { moved }

    @Test fun aScreenThatShowsSomethingCanBeActedOn() {
        assertNull(reason(topTask = 7))
        assertNull(reason(window = true))
        assertNull(reason(topTask = 3, target = null))
    }

    @Test fun anEmptyScreenSaysWhereTheAppWent() {
        assertEquals("no_app_open", reason(target = null))
        assertEquals("app_closed", reason())
        assertEquals("app_closed", reason(target = -1, moved = true))
        assertEquals("app_on_user_screen", reason(moved = true))
    }
}
