package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryCodeTest {
    @Test fun usesTheRotatedCodeFromTheRecoveryReceiptWhenPresent() = runBlocking {
        val receipt = buildJsonObject { put("recovery_code", "rotated-code") }
        assertEquals("rotated-code", recoveryCodeFromReceipt(receipt) { error("Unexpected GET") })
    }

    @Test fun retryReceiptWithoutACodeUsesAnAuthenticatedRead() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val receipt = buildJsonObject { put("patient_id", "account") }
            server.enqueue(MockResponse().setBody("""{"recovery_code":"current-code"}"""))
            assertEquals("current-code", recoveryCodeFromReceipt(receipt, client::accountRecoveryCode))
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/app/v1/account/recovery-code", request.path)
            assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
        }
    }
}
