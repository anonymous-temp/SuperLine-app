package com.superline.app.bootstrap

import com.superline.app.net.SuperlineHttpError
import com.superline.app.release.consentAllowsConnection
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The sign-in methods the server offers (`GET /app/v1/auth/methods`; bootstrap carries the same `login` object).
 * Anything else (an older server, a failed request, a malformed reply) means recovery codes only: the 1.0.5 first-run page.
 */
internal data class LoginMethods(val sms: Boolean, val recoveryCode: Boolean = true) {
    companion object {
        val RECOVERY_ONLY = LoginMethods(sms = false)

        fun decode(root: JsonObject): LoginMethods {
            val login = root["login"] as? JsonObject ?: return RECOVERY_ONLY
            fun flag(name: String) = (login[name] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            return LoginMethods(sms = flag("sms") == true, recoveryCode = flag("recovery_code") ?: true)
        }
    }
}

/** How long the 「获取验证码」 button waits: [seconds] counted from [startedAtMillis] on a monotonic clock. */
internal data class ResendWait(val startedAtMillis: Long, val seconds: Int) {
    fun remaining(nowMillis: Long): Int =
        ((startedAtMillis + seconds * 1000L - nowMillis + 999) / 1000).toInt().coerceIn(0, seconds)
}

/** Exact format rules for sign-in by mobile number; the server checks the same and decides everything else. */
internal object PhoneLogin {
    const val CODE_LENGTH = 6
    const val DEFAULT_RESEND_SECONDS = 60
    private const val MAX_INPUT = 16
    private val mobile = Regex("1[3-9][0-9]{9}")

    /** What the number field keeps of typed or pasted text: ASCII digits and a leading plus. */
    fun phoneInput(raw: String): String = buildString {
        for (c in raw) if (c in '0'..'9' || (c == '+' && isEmpty())) append(c)
    }.take(MAX_INPUT)

    /** The 11-digit mainland mobile number in the field (a +86, 0086 or 86 prefix is allowed), or null. */
    fun normalize(raw: String): String? {
        var value = raw.filterNot { it.isWhitespace() || it == '-' }
        for (prefix in listOf("+86", "0086", "86")) {
            if (value.startsWith(prefix) && value.length == prefix.length + 11) {
                value = value.removePrefix(prefix)
                break
            }
        }
        return value.takeIf { mobile.matches(it) }
    }

    fun codeInput(raw: String): String = raw.filter { it in '0'..'9' }.take(CODE_LENGTH)

    fun validCode(code: String): Boolean = code.length == CODE_LENGTH && code.all { it in '0'..'9' }

    /** Whether 「获取验证码」 can be tapped: the number is whole and no wait or send is running. */
    fun canAskForCode(phone: String, remaining: Int, sending: Boolean): Boolean =
        normalize(phone) != null && remaining == 0 && !sending

    /** First-run page: a code is sent only once the terms are agreed, since the number then leaves the phone. */
    fun canSend(legalVersion: String?, consentChecked: Boolean, phone: String, remaining: Int, sending: Boolean): Boolean =
        consentAllowsConnection(legalVersion, consentChecked) && canAskForCode(phone, remaining, sending)

    /** Said when 「获取验证码」 is tapped before the terms are agreed. */
    fun consentFirst(legalVersion: String?): String =
        if (legalVersion.isNullOrBlank()) "协议还没加载出来，请稍后再试。" else "请先勾选同意《用户协议》和《隐私政策》。"

    fun canSignIn(legalVersion: String?, consentChecked: Boolean, phone: String, code: String): Boolean =
        consentAllowsConnection(legalVersion, consentChecked) && normalize(phone) != null && validCode(code)

    fun resendLabel(remaining: Int): String = if (remaining > 0) "$remaining 秒后重发" else "获取验证码"

    /** The server's wait in seconds for a refused send (`Retry-After`), when it gave one. */
    fun retryAfter(error: Exception): Int? = (error as? SuperlineHttpError)?.retryAfterSeconds?.takeIf { it in 1..3600 }

    /** What the person reads when a send or a sign-in fails, chosen by the server's stable reason, then by status. */
    fun message(error: Exception): String {
        val http = error as? SuperlineHttpError ?: return "连接失败，请检查网络后重试。"
        return when (http.reason) {
            "invalid_phone" -> "请输入 11 位手机号。"
            "invalid_sms_code" -> "验证码不对或已过期，请重新获取。"
            "sms_resend_wait" -> "验证码刚发过，请稍等再重新获取。"
            "sms_number_hour", "sms_number_day", "sms_device_hour", "sms_ip_hour", "sms_day" -> "获取验证码太频繁，请稍后再试。"
            "sms_send_failed" -> "验证码没有发出去，请稍后再试。"
            "sms_unavailable" -> "暂时不能用手机号登录，请换一种方式。"
            "phone_bound_elsewhere" -> "这个手机号已绑定其他账号。"
            "phone_already_set" -> "这个账号已经绑定了别的手机号。"
            "account_deleting" -> "这个手机号的账号正在注销，请稍后再试。"
            else -> when (http.status) {
                401 -> "此设备的账号已退出。"
                429 -> "尝试次数过多，请稍后再试。"
                503 -> "服务暂时不可用，请稍后再试。"
                else -> "连接失败，请检查网络后重试。"
            }
        }
    }
}
