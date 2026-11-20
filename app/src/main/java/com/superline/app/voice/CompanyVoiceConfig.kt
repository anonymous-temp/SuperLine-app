package com.superline.app.voice

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class CompanyVoiceConfig(val url: String, val finishTimeoutMs: Long) {
    companion object {
        private const val DEFAULT_FINISH_TIMEOUT_S = 30L

        fun addToRecord(record: JsonObject, voice: JsonObject?): JsonObject {
            val snapshot = voice?.filterKeys { it == "realtime_url" || it == "finish_timeout_s" }?.let(::JsonObject)
            return JsonObject(record + ("voice" to (snapshot ?: JsonNull)))
        }

        fun read(savedRecord: String?, scope: String): CompanyVoiceConfig? {
            val record = savedRecord?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                ?: return null
            if (record["scope"] != JsonPrimitive(scope) || record["complete"] != JsonPrimitive(true)) return null
            val voice = record["voice"] as? JsonObject ?: return null
            val rawUrl = (voice["realtime_url"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
            if (uri.scheme !in setOf("ws", "wss") || uri.host == null || uri.rawUserInfo != null || uri.rawFragment != null) {
                return null
            }
            val url = rawUrl.replaceFirst("ws", "http").toHttpUrlOrNull() ?: return null
            if (url.host.trimEnd('.') in setOf("43.248.117.129", "staic.evimed.com")) return null
            val seconds = (voice["finish_timeout_s"] as? JsonPrimitive)?.content?.toLongOrNull()
                ?.takeIf { it in 1..Long.MAX_VALUE / 1_000 } ?: DEFAULT_FINISH_TIMEOUT_S
            return CompanyVoiceConfig(rawUrl, seconds * 1_000)
        }
    }
}
