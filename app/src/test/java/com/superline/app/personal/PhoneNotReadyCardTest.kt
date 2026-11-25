package com.superline.app.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNotReadyCardTest {
    @Test fun theCardOffersSetupUntilPhoneControlIsReadyAndThenOneTapRetry() {
        assertEquals(PhoneCardAction.Setup, phoneCardAction(phoneReady = false))
        assertEquals(PhoneCardAction.Retry, phoneCardAction(phoneReady = true))
        assertEquals("手机操作开好了，再试一次", phoneRetryRequest())
        assertEquals("task_phone_not_ready", TASK_PHONE_NOT_READY)
    }
}
