package com.superline.app.bootstrap

import android.app.ActivityManager
import android.content.Context
import com.superline.app.net.SuperlineClient
import com.superline.app.release.PublicRelease
import com.superline.app.release.consentAllowsConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.buildJsonObject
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
    private val active = MutableStateFlow(!deletionPending && (!openEnrollment || prefs.getBoolean("active", false)))
    val ready = active.asStateFlow()

    suspend fun connect(legalVersion: String?, consentChecked: Boolean, code: String? = null) {
        check(consentAllowsConnection(legalVersion, consentChecked, code != null, code.orEmpty()))
        publicRelease.accept(checkNotNull(legalVersion))
        val result = if (code == null) client.post("/app/v1/enroll", buildJsonObject {})
        else client.post("/app/v1/recover", buildJsonObject { put("recovery_code", code) })
        check(result["patient_id"]?.jsonPrimitive?.isString == true)
        check(prefs.edit().putBoolean("active", true).commit())
        active.value = true
    }

    suspend fun recoveryCode() = client.accountRecoveryCode()

    suspend fun rotateRecoveryCode() = client.rotateAccountRecoveryCode()

    fun clearDeletedAccount() {
        check(deletionComplete)
        check(context.getSystemService(ActivityManager::class.java).clearApplicationUserData())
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
