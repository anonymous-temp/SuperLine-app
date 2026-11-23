package com.superline.app.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XiaoyinStatusTest {
    @Test fun pendingInputVoiceTasksAndModelWorkHaveStablePriority() {
        assertEquals(XiaoyinStatus.Waiting, XiaoyinStatus.resolve(true, true, true, true))
        assertEquals(XiaoyinStatus.Listening, XiaoyinStatus.resolve(false, true, true, true))
        assertEquals(XiaoyinStatus.Working, XiaoyinStatus.resolve(false, false, true, true))
        assertEquals(XiaoyinStatus.Thinking, XiaoyinStatus.resolve(false, false, false, true))
    }

    @Test fun idleShowsNoStatusLineSoTheMicrophoneIsNeverImplied() {
        assertNull(XiaoyinStatus.resolve(false, false, false, false))
    }

    @Test fun statusWordsAreShortAndNeverDescribeFailures() {
        assertEquals(listOf("在听", "在想", "在办", "等你"), XiaoyinStatus.values().map { it.label })
    }

    @Test fun anUnansweredConfirmationCardReadsAsWaitingEvenWhileBusy() {
        assertEquals(XiaoyinStatus.Waiting, XiaoyinStatus.resolve(false, false, false, true, confirming = true))
        assertEquals(XiaoyinStatus.Thinking, XiaoyinStatus.resolve(false, false, false, true, confirming = false))
    }
}
