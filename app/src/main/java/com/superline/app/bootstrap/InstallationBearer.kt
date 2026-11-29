package com.superline.app.bootstrap

import android.content.Context
import com.wangzan101.mika.BuildConfig
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Generate a per-installation bearer while retaining the R18 credential on private builds. */
internal object InstallationBearer {
    fun hasIdentity(context: Context): Boolean {
        val prefs = context.getSharedPreferences("superline-device", Context.MODE_PRIVATE)
        return prefs.contains("bearer") || prefs.contains("nonce")
    }

    @Synchronized fun get(context: Context): String {
        if (BuildConfig.SUPERLINE_OPEN_ENROLLMENT) {
            val prefs = context.getSharedPreferences("superline-device", Context.MODE_PRIVATE)
            return prefs.getString("bearer", null) ?: ("sl2." + ByteArray(32).also(SecureRandom()::nextBytes)
                .joinToString("") { "%02x".format(it) }).also {
                check(prefs.edit().putString("bearer", it).commit())
            }
        }
        val grant = BuildConfig.SUPERLINE_DEVICE_TOKEN
        if (!grant.startsWith("enroll_")) return grant
        val prefs = context.getSharedPreferences("superline-device", Context.MODE_PRIVATE)
        val nonce = prefs.getString("nonce", null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString("nonce", it).commit())
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(grant.toByteArray(), "HmacSHA256"))
        val signature = mac.doFinal(nonce.toByteArray()).joinToString("") { "%02x".format(it) }
        return "sl1.$nonce.$signature"
    }
}
