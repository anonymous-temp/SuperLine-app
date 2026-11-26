package com.superline.app.bootstrap

import android.content.Context
import com.wangzan101.mika.BuildConfig
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The private distribution grant can enroll an installation. Only its local bearer reads its record. */
internal object InstallationBearer {
    @Synchronized fun get(context: Context): String {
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
