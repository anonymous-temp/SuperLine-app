package com.wangzan101.mika.cap.phone.shell

import android.view.Display
import org.junit.Assert.*
import org.junit.Test

class MainScreenTaskUseTest {
    @Test fun readsOnlyResumedTaskIdsFromActivityManager() {
        val dump = """
            topResumedActivity=ActivityRecord{1830 u0 example/.Main t81}
            mResumedActivity: ActivityRecord{9081 u0 example/.Other t5}
            topPausingActivity=ActivityRecord{8632 u0 example/.Hidden t42}
            * Hist #0: ActivityRecord{1184 u0 example/.Background t64}
        """.trimIndent()
        assertEquals(setOf(81, 5), resumedTaskIds(dump))
    }

    @Test fun backgroundTaskInRecentsCanBeReusedWithoutRestartingOrPausing() {
        val main = Display.DEFAULT_DISPLAY
        val agent = 9
        assertFalse(taskInUseOnMain(main, visible = false, resumed = false))
        assertEquals(ColdStart.WARM, ColdStart.decide(listOf(main), agent, taskInUseOnMain(main, false, false)))

        assertTrue(taskInUseOnMain(main, visible = true, resumed = false))
        assertTrue(taskInUseOnMain(main, visible = false, resumed = true))
        assertFalse(taskInUseOnMain(agent, visible = true, resumed = true))
        assertEquals(ColdStart.IN_USE, ColdStart.decide(listOf(main), agent, taskInUseOnMain(main, true, false)))
    }
}
