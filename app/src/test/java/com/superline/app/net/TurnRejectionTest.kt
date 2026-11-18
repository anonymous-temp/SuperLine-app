package com.superline.app.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnRejectionTest {
    @Test fun onlyRequestsTheServerWillRefuseAgainLeaveTheOutbox() {
        for (status in listOf(400, 404, 409, 413, 422)) assertTrue("$status", SuperlineClient.permanentRejection(status))
        for (status in listOf(401, 403, 408, 425, 429, 500, 502, 503)) assertFalse("$status", SuperlineClient.permanentRejection(status))
    }
}
