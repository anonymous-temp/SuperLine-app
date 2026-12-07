package com.superline.app.bootstrap

import android.app.ActivityManager
import android.content.Context
import com.superline.app.net.SuperlineClient
import com.superline.app.release.PublicRelease
import com.superline.app.release.consentAllowsConnection
import com.superline.core.mcp.wireString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal class InstallationAccount(
    private val context: Context,
    private val client: SuperlineClient,
    token: String,
    private val publicRelease: PublicRelease,
) {
    private val prefs = context.getSharedPreferences("superline-account", Context.MODE_PRIVATE)
    private val openEnrollment = token.startsWith("sl2.")
    val supported = openEnrollment || token.startsWith("sl1.")
    val deletionPending: Boolean get() = prefs.getBoolean("deletion_pending", false)
    val deletionComplete: Boolean get() = prefs.getBoolean("deletion_complete", false)
    /** Logged out on this phone; the local data is wiped next, as after a deletion. */
    val signedOut: Boolean get() = prefs.getBoolean("signed_out", false)
    /** Logging out leads to the first-run page (start, or sign in with a recovery code), which only open enrollment has. */
    val canSignOut: Boolean get() = openEnrollment
    private val awaitingRecoveryCode = MutableStateFlow(prefs.getBoolean("recovery_code_pending", false))
    val recoveryCodePending = awaitingRecoveryCode.asStateFlow()
    private val active = MutableStateFlow(!awaitingRecoveryCode.value && !deletionPending && !signedOut &&
        (!openEnrollment || prefs.getBoolean("active", false)))
    val ready = active.asStateFlow()
    private var recoveryReceipt: JsonObject? = null

    suspend fun connect(legalVersion: String?, consentChecked: Boolean, code: String? = null) {
        check(consentAllowsConnection(legalVersion, consentChecked, code != null, code.orEmpty()))
        publicRelease.accept(checkNotNull(legalVersion))
        val result = if (code == null) client.post("/app/v1/enroll", buildJsonObject {})
        else client.post("/app/v1/recover", buildJsonObject { put("recovery_code", code) })
        check(result["patient_id"]?.jsonPrimitive?.isString == true)
        if (code == null) activate()
        else {
            check(prefs.edit().putBoolean("recovery_code_pending", true).commit())
            recoveryReceipt = result
            awaitingRecoveryCode.value = true
        }
    }

    // The recover retry can return just the account ID. Reading the current code never rotates it.
    suspend fun recoveredRecoveryCode(): String = recoveryCodeFromReceipt(recoveryReceipt, ::recoveryCode)

    fun acknowledgeRecoveryCode() {
        check(awaitingRecoveryCode.value)
        activate()
        recoveryReceipt = null
    }

    private fun activate() {
        check(prefs.edit().putBoolean("active", true).remove("recovery_code_pending").commit())
        awaitingRecoveryCode.value = false
        active.value = true
    }

    /** The server's sign-in methods; when they cannot be read, recovery codes only (the 1.0.5 first-run page). */
    suspend fun loginMethods(): LoginMethods = try {
        client.loginMethods()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        LoginMethods.RECOVERY_ONLY
    }

    /** First-run page: the terms are agreed before the number leaves the phone. Returns the seconds until a resend. */
    suspend fun sendSignInCode(legalVersion: String?, consentChecked: Boolean, phone: String): Int {
        check(PhoneLogin.canSend(legalVersion, consentChecked, phone, remaining = 0, sending = false))
        publicRelease.accept(checkNotNull(legalVersion))
        return client.sendSmsCode(checkNotNull(PhoneLogin.normalize(phone)))
    }

    /** First-run page: sign in with the number and its code (the server moves, binds or opens the account). */
    suspend fun connectWithPhone(legalVersion: String?, consentChecked: Boolean, phone: String, code: String) {
        check(PhoneLogin.canSignIn(legalVersion, consentChecked, phone, code))
        publicRelease.accept(checkNotNull(legalVersion))
        val result = client.verifySmsCode(checkNotNull(PhoneLogin.normalize(phone)), code)
        check(result["patient_id"]?.jsonPrimitive?.isString == true)
        check(prefs.edit().putBoolean("active", true).commit())
        active.value = true
    }

    /** Account page: the masked number bound to this account, or null. */
    suspend fun phone(): String? = client.accountPhone()

    suspend fun sendBindingCode(phone: String): Int = client.sendSmsCode(checkNotNull(PhoneLogin.normalize(phone)))

    /** Account page: bind the number to this account; returns the masked number to show. */
    suspend fun bindPhone(phone: String, code: String): String {
        check(PhoneLogin.validCode(code))
        val normalized = checkNotNull(PhoneLogin.normalize(phone))
        val result = client.verifySmsCode(normalized, code)
        return (result["phone"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it.length <= 32 }
            ?: "${normalized.take(3)}****${normalized.takeLast(4)}"
    }

    suspend fun recoveryCode() = client.accountRecoveryCode()

    suspend fun rotateRecoveryCode() = client.rotateAccountRecoveryCode()

    /**
     * After a deletion or a log-out: erase this app's data on the phone. A deletion lets the system do it, which also
     * closes the app. A log-out restarts the app at its first-run page, where the person signs in again ([LocalReset]).
     */
    fun clearLocalData() {
        check(deletionComplete || signedOut)
        if (!deletionComplete) LocalResetStart.restart(context)
        else check(context.getSystemService(ActivityManager::class.java).clearApplicationUserData())
    }

    /**
     * Log out on this phone. Nothing is asked of the server: the account stays as it is and opens again with its recovery
     * code. What follows is the deletion's own local step: the first-run page shows, and [clearLocalData] erases the data.
     */
    fun signOut() {
        check(canSignOut)
        check(prefs.edit().putBoolean("signed_out", true).commit())
        active.value = false
    }

    suspend fun delete() {
        if (deletionComplete) return
        check(prefs.edit().putBoolean("deletion_pending", true).commit())
        repeat(8) {
            val result = client.post("/app/v1/account/delete", buildJsonObject { put("confirm", true) })
            when (result["status"]?.jsonPrimitive?.content) {
                "deleted" -> {
                    check(prefs.edit().putBoolean("deletion_complete", true).commit())
                    active.value = false
                    return
                }
                "pending" -> delay(1500)
                else -> error("Invalid deletion status")
            }
        }
        error("Deletion is still pending")
    }
}


internal suspend fun recoveryCodeFromReceipt(receipt: JsonObject?, readCurrent: suspend () -> String): String =
    receipt?.wireString("recovery_code")?.takeIf(String::isNotBlank) ?: readCurrent().also { check(it.isNotBlank()) }
