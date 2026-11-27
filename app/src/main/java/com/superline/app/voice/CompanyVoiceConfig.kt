package com.superline.app.voice

import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class CompanyVoiceConfig(val url: String, val finishTimeoutMs: Long) {
    companion object {
        private const val DEFAULT_FINISH_TIMEOUT_S = 30L

        fun read(context: android.content.Context): CompanyVoiceConfig? =
            from(com.superline.app.bootstrap.ManagedConfig.voice(context))

        fun installationHeaders(address: String, apiBase: String, bearer: () -> String): Map<String, String> {
            if (!address.startsWith("wss://")) return emptyMap()
            val target = address.replaceFirst("wss://", "https://").toHttpUrlOrNull() ?: return emptyMap()
            val api = apiBase.toHttpUrlOrNull() ?: return emptyMap()
            if (!api.isHttps || api.host != target.host || api.port != target.port ||
                target.encodedPath != "/inputbase/voice-input/realtime" || target.encodedQuery != null ||
                target.encodedUsername.isNotEmpty() || target.encodedPassword.isNotEmpty()) return emptyMap()
            return mapOf("Authorization" to "Bearer ${bearer()}")
        }

        fun from(voice: com.superline.app.bootstrap.ManagedVoice?): CompanyVoiceConfig? {
            val rawUrl = voice?.realtimeUrl ?: return null
            val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
            if (uri.scheme !in setOf("ws", "wss") || uri.host == null || uri.rawUserInfo != null ||
                uri.rawFragment != null || uri.rawQuery != null || uri.rawPath != "/inputbase/voice-input/realtime") {
                return null
            }
            val url = rawUrl.replaceFirst("ws", "http").toHttpUrlOrNull() ?: return null
            if (uri.scheme == "ws" && url.host !in setOf("127.0.0.1", "::1", "localhost")) return null
            if (url.host.trimEnd('.') in setOf("43.248.117.129", "staic.evimed.com")) return null
            val seconds = voice.finishTimeoutSeconds
                ?.takeIf { it in 1..Long.MAX_VALUE / 1_000 } ?: DEFAULT_FINISH_TIMEOUT_S
            return CompanyVoiceConfig(rawUrl, seconds * 1_000)
        }
    }
}
