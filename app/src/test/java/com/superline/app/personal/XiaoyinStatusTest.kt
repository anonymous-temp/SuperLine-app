package com.superline.app.personal

import org.junit.Assert.assertEquals
import org.junit.Test

class XiaoyinStatusTest {
    @Test fun pendingInputVoiceTasksAndModelWorkHaveStablePriority() {
        assertEquals(XiaoyinStatus.Waiting, XiaoyinStatus.resolve(true, true, true, true, "completed"))
        assertEquals(XiaoyinStatus.Listening, XiaoyinStatus.resolve(false, true, true, true, "completed"))
        assertEquals(XiaoyinStatus.Working, XiaoyinStatus.resolve(false, false, true, true, "completed"))
        assertEquals(XiaoyinStatus.Thinking, XiaoyinStatus.resolve(false, false, false, true, "completed"))
        assertEquals(XiaoyinStatus.Done, XiaoyinStatus.resolve(false, false, false, false, "completed"))
        assertEquals(XiaoyinStatus.Listening, XiaoyinStatus.resolve(false, false, false, false, null))
    }

    @Test fun failureAndPartialResultsNeverSayDone() {
        for (phase in listOf("failed", "partial")) {
            assertEquals(XiaoyinStatus.Failed, XiaoyinStatus.resolve(false, false, false, false, phase))
        }
        assertEquals(XiaoyinStatus.Listening, XiaoyinStatus.resolve(false, false, false, false, "cancelled"))
    }
}
