package com.superline.core.mcp

import org.junit.Assert.assertFalse
import org.junit.Test

class ConfirmFeedbackTest {
    // R18: the feedback names no patient and assumes no address form; the persona says how to address him or her.
    @Test fun feedbackNamesNoOne() {
        val all = listOf(ConfirmFeedback.Dismissed, ConfirmFeedback.Confirmed, ConfirmFeedback.NoCard, ConfirmFeedback.TimedOut,
            ConfirmFeedback.Changed, ConfirmFeedback.Invalid, ConfirmFeedback.NotAccepted, ConfirmFeedback.Unverified,
            ConfirmFeedback.TrialStarted, ConfirmFeedback.Closed) + ConfirmKind.entries.map(ConfirmFeedback::declined)
        for (text in all) assertFalse(text, Regex("叔|阿姨|大爷|他|她").containsMatchIn(text))
    }
}
