package com.superline.app.bootstrap

import java.security.MessageDigest
import java.util.UUID

/** The legacy URL is retained only as hash input for installations with existing local data. */
internal class InstallationScope private constructor(private val seed: String, private val bearer: String) {
    val installation: String get() = hash(bearer)
    fun patient(id: String): String = hash("$bearer\n$id")

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest("$seed\n$value".toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        fun load(
            stored: String?,
            legacyBase: String?,
            bearer: () -> String,
            save: (String) -> Unit,
        ): InstallationScope {
            val seed = stored ?: (legacyBase ?: UUID.randomUUID().toString()).also(save)
            return InstallationScope(seed, bearer())
        }
    }
}
