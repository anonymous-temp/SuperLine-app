package com.superline.app.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNotReadyCardTest {
    @Test fun theCardOffersSetupUntilPhoneControlIsReadyAndThenOneTapRetry() {
        assertEquals(PhoneCardAction.Setup, phoneCardAction(phoneReady = false))
        assertEquals(PhoneCardAction.Retry, phoneCardAction(phoneReady = true))
        val request = phoneRetryRequest("打开微信给王医生留言")
        assertTrue("打开微信给王医生留言" in request)
        assertEquals("task_phone_not_ready", TASK_PHONE_NOT_READY)
    }
}
