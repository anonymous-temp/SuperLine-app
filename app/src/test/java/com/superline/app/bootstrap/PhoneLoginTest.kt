package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Numbers here are in the 154 segment, which no mainland operator issues. */
class PhoneLoginTest {
    private fun methods(text: String) = LoginMethods.decode(Json.parseToJsonElement(text).jsonObject)

    @Test fun readsTheAdvertisedMethodsAndOtherwiseOffersRecoveryCodesOnly() {
        assertEquals(LoginMethods(sms = true), methods("""{"login":{"sms":true,"recovery_code":true},"server_time":"t"}"""))
        assertEquals(LoginMethods(sms = false), methods("""{"login":{"sms":false,"recovery_code":true}}"""))
        assertTrue(methods("""{"login":{"sms":true}}""").sms)
        // An older server, or anything malformed: the 1.0.5 first-run page.
        for (text in listOf("{}", """{"login":true}""", """{"login":null}""", """{"login":{}}""", """{"login":{"sms":"true"}}""",
            """{"login":{"sms":1}}""", """{"sms":true}""")) {
            assertEquals(text, LoginMethods.RECOVERY_ONLY, methods(text))
        }
    }

    @Test fun acceptsMainlandMobileNumbersInTheUsualSpellings() {
        for (raw in listOf("15400000001", "154 0000 0001", "+86 154-0000-0001", "+8615400000001", "008615400000001", "8615400000001")) {
            assertEquals(raw, "15400000001", PhoneLogin.normalize(raw))
        }
        for (raw in listOf("", "1540000000", "154000000012", "12400000001", "+115400000001", "1540000000a", "+86154000000")) {
            assertNull(raw, PhoneLogin.normalize(raw))
        }
        assertEquals("+8615400000001", PhoneLogin.phoneInput("+86 154-0000-0001"))
        assertEquals("15400000001", PhoneLogin.phoneInput("154+0000 0001"))
        assertEquals(16, PhoneLogin.phoneInput("1".repeat(40)).length)
    }

    @Test fun codesAreSixAsciiDigits() {
        assertEquals("123456", PhoneLogin.codeInput(" 12-34 56 7"))
        assertEquals("", PhoneLogin.codeInput("１２３"))
        assertTrue(PhoneLogin.validCode("012345"))
        for (code in listOf("", "12345", "1234567", "12345a", "１２３４５６")) assertFalse(code, PhoneLogin.validCode(code))
    }

    @Test fun theResendButtonCountsDownTheServersWait() {
        val wait = ResendWait(startedAtMillis = 10_000, seconds = 60)
        assertEquals(60, wait.remaining(9_000))
        assertEquals(60, wait.remaining(10_000))
        assertEquals(60, wait.remaining(10_001))
        assertEquals(59, wait.remaining(11_000))
        assertEquals(1, wait.remaining(69_999))
        assertEquals(0, wait.remaining(70_000))
        assertEquals(0, wait.remaining(1_000_000))
        assertEquals("获取验证码", PhoneLogin.resendLabel(0))
        assertEquals("60 秒后重发", PhoneLogin.resendLabel(60))
    }

    @Test fun aCodeIsSentOnlyAfterTheTermsAndSignInNeedsAWholeNumberAndCode() {
        val version = "2026-12-02"
        assertTrue(PhoneLogin.canAskForCode("15400000001", remaining = 0, sending = false))
        assertFalse(PhoneLogin.canAskForCode("15400000001", remaining = 3, sending = false))
        assertFalse(PhoneLogin.canAskForCode("15400000001", remaining = 0, sending = true))
        assertFalse(PhoneLogin.canAskForCode("154", remaining = 0, sending = false))
        assertTrue(PhoneLogin.canSend(version, true, "15400000001", 0, false))
        assertFalse(PhoneLogin.canSend(version, false, "15400000001", 0, false))
        assertFalse(PhoneLogin.canSend(null, true, "15400000001", 0, false))
        assertEquals("请先勾选同意《用户协议》和《隐私政策》。", PhoneLogin.consentFirst(version))
        assertEquals("协议还没加载出来，请稍后再试。", PhoneLogin.consentFirst(null))

        assertTrue(PhoneLogin.canSignIn(version, true, "154 0000 0001", "123456"))
        assertFalse(PhoneLogin.canSignIn(version, false, "15400000001", "123456"))
        assertFalse(PhoneLogin.canSignIn(null, true, "15400000001", "123456"))
        assertFalse(PhoneLogin.canSignIn(version, true, "1540000000", "123456"))
        assertFalse(PhoneLogin.canSignIn(version, true, "15400000001", "12345"))
    }

    @Test fun failuresAreWordedByTheServersReasonThenByStatus() {
        fun message(status: Int, reason: String? = null) = PhoneLogin.message(SuperlineHttpError(status, reason = reason))
        assertEquals("验证码不对或已过期，请重新获取。", message(401, "invalid_sms_code"))
        assertEquals("这个手机号已绑定其他账号。", message(409, "phone_bound_elsewhere"))
        assertEquals("这个账号已经绑定了别的手机号。", message(409, "phone_already_set"))
        assertEquals("验证码刚发过，请稍等再重新获取。", message(429, "sms_resend_wait"))
        assertEquals("获取验证码太频繁，请稍后再试。", message(429, "sms_number_day"))
        assertEquals("暂时不能用手机号登录，请换一种方式。", message(503, "sms_unavailable"))
        assertEquals("尝试次数过多，请稍后再试。", message(429, "enrollment_ip_hour"))
        assertEquals("服务暂时不可用，请稍后再试。", message(503))
        assertEquals("连接失败，请检查网络后重试。", PhoneLogin.message(IOException("offline")))
        assertEquals(42, PhoneLogin.retryAfter(SuperlineHttpError(429, retryAfterSeconds = 42)))
        assertNull(PhoneLogin.retryAfter(SuperlineHttpError(429)))
    }

    @Test fun theClientAsksForMethodsWithoutTheTokenAndKeepsEachRefusalsReason() = runBlocking<Unit> {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            server.enqueue(MockResponse().setBody("""{"login":{"sms":true,"recovery_code":true}}"""))
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"not found"}"""))
            server.enqueue(MockResponse().setBody("""{"sent":true,"resend_after":60,"expires_in":300}"""))
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "37")
                .setBody("""{"reason":"sms_resend_wait","retry_after":37,"error":"x"}"""))
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"reason":"Phone Bound!","error":"x"}"""))
            server.enqueue(MockResponse().setBody("""{"patient_id":"P400001","phone":"154****0001"}"""))
            server.enqueue(MockResponse().setBody("""{"phone":"154****0001"}"""))
            server.enqueue(MockResponse().setBody("""{"phone":null}"""))

            assertEquals(LoginMethods(sms = true), client.loginMethods())
            val asked = server.takeRequest()
            assertEquals("/app/v1/auth/methods", asked.path)
            assertNull(asked.getHeader("Authorization"))
            // An older server has no such route; the account treats any failure as recovery codes only.
            assertEquals(404, (runCatching { client.loginMethods() }.exceptionOrNull() as SuperlineHttpError).status)
            server.takeRequest()

            assertEquals(60, client.sendSmsCode("15400000001"))
            val send = server.takeRequest()
            assertEquals("/app/v1/auth/sms/send", send.path)
            assertEquals("POST", send.method)
            assertEquals("Bearer $FAKE_TOKEN", send.getHeader("Authorization"))
            assertEquals("""{"phone":"15400000001"}""", send.body.readUtf8())

            val wait = runCatching { client.sendSmsCode("15400000001") }.exceptionOrNull() as SuperlineHttpError
            assertEquals(429, wait.status)
            assertEquals("sms_resend_wait", wait.reason)
            assertEquals(37, wait.retryAfterSeconds)
            server.takeRequest()

            // A reason that is not a plain identifier is not kept; the status still words the failure.
            val odd = runCatching { client.verifySmsCode("15400000001", "123456") }.exceptionOrNull() as SuperlineHttpError
            assertEquals(409, odd.status)
            assertNull(odd.reason)
            server.takeRequest()

            assertEquals("P400001", client.verifySmsCode("15400000001", "123456")["patient_id"].toString().trim('"'))
            val verify = server.takeRequest()
            assertEquals("/app/v1/auth/sms/verify", verify.path)
            assertEquals("""{"phone":"15400000001","code":"123456"}""", verify.body.readUtf8())

            assertEquals("154****0001", client.accountPhone())
            assertEquals("/app/v1/account/phone", server.takeRequest().path)
            assertNull(client.accountPhone())
            server.takeRequest()
        }
    }
}
