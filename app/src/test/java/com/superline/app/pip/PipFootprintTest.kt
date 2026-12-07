package com.superline.app.pip

import org.junit.Assert.assertEquals
import org.junit.Test

class PipFootprintTest {
    @Test fun theListLeavesTheWindowsRealHeightAndNothingWithoutAWindow() {
        assertEquals(236, pipFootprint(220f, 16f, areaHeight = 1000f, topInset = 100f, bottomInset = 100f, minimumList = 72f))
        assertEquals(0, pipFootprint(0f, 16f, areaHeight = 1000f, topInset = 100f, bottomInset = 100f, minimumList = 72f))
    }

    @Test fun aShortScreenKeepsRoomForMessages() {
        assertEquals(128, pipFootprint(220f, 16f, areaHeight = 600f, topInset = 100f, bottomInset = 300f, minimumList = 72f))
        assertEquals(0, pipFootprint(220f, 16f, areaHeight = 300f, topInset = 100f, bottomInset = 200f, minimumList = 72f))
    }
}
