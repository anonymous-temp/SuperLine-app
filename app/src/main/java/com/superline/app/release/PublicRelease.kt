package com.superline.app.release

import android.content.Context
import com.superline.app.net.SuperlineClient
import com.wangzan101.mika.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class ReleaseManifest(
    @SerialName("version_name") val versionName: String,
    @SerialName("version_code") val versionCode: Int,
    @SerialName("min_supported_code") val minSupportedCode: Int,
    val url: String,
    val notes: List<String>,
    @SerialName("legal_version") val legalVersion: String,
) {
    init {
        require(versionName.isNotBlank() && legalVersion.isNotBlank() && minSupportedCode in 0..versionCode)
    }

    fun updateFor(installed: Int): UpdateNeed = when {
        installed < minSupportedCode -> UpdateNeed.Required
        installed < versionCode -> UpdateNeed.Available
        else -> UpdateNeed.Current
    }
}

internal enum class UpdateNeed { Current, Available, Required }

internal enum class LegalDocument(val title: String, val path: String) {
    Terms("用户协议", "/legal/terms"),
    Privacy("隐私政策", "/legal/privacy"),
}

internal fun consentAllowsConnection(
    version: String?,
    checked: Boolean,
    recovering: Boolean = false,
    recoveryCode: String = "",
): Boolean = !version.isNullOrBlank() && checked && (!recovering || recoveryCode.isNotBlank())

internal fun feedbackBody(text: String, contact: String, appVersion: String, androidVersion: String) =
    buildJsonObject {
        put("text", text.trim().also { require(it.isNotEmpty()) })
        contact.trim().takeIf(String::isNotEmpty)?.let { put("contact", it) }
        put("app_version", appVersion)
        androidVersion.takeIf(String::isNotBlank)?.let { put("android_version", it) }
    }

internal class PublicRelease(context: Context, private val client: SuperlineClient) {
    private val prefs = context.getSharedPreferences("superline-public-release", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val checkLock = Mutex()
    private val _manifest = MutableStateFlow(prefs.getString("manifest", null)?.let { raw ->
        runCatching { json.decodeFromString<ReleaseManifest>(raw) }.getOrNull()
    })
    val manifest = _manifest.asStateFlow()
    private val _legalVersion = MutableStateFlow(_manifest.value?.legalVersion)
    val legalVersion = _legalVersion.asStateFlow()
    private val _accepted = MutableStateFlow(prefs.getString("accepted_legal_version", null))
    val accepted = _accepted.asStateFlow()
    private val _checking = MutableStateFlow(false)
    val checking = _checking.asStateFlow()
    private val _dismissedUpdate = MutableStateFlow<Int?>(null)
    val dismissedUpdate = _dismissedUpdate.asStateFlow()
    private val _deferredLegal = MutableStateFlow<String?>(null)
    val deferredLegal = _deferredLegal.asStateFlow()

    fun dismissUpdate(versionCode: Int) {
        _dismissedUpdate.value = versionCode
    }

    suspend fun checkForUpdate(manual: Boolean = false): ReleaseManifest? = checkLock.withLock {
        val now = System.currentTimeMillis()
        val previous = prefs.getLong("last_checked_at", 0L)
        if (!manual && now - previous in 0 until CHECK_INTERVAL_MS) return@withLock _manifest.value
        prefs.edit().putLong("last_checked_at", now).apply()
        _checking.value = true
        try {
            val raw = client.releaseManifest()
            val next = json.decodeFromJsonElement(ReleaseManifest.serializer(), raw)
            val validated = next.copy(url = client.downloadUrl(next.url))
            prefs.edit().putString("manifest", json.encodeToString(ReleaseManifest.serializer(), validated)).apply()
            if (manual) _dismissedUpdate.value = null
            _manifest.value = validated
            _legalVersion.value = validated.legalVersion
            validated
        } finally {
            _checking.value = false
        }
    }

    suspend fun currentLegalVersion() = checkLock.withLock {
        client.legalVersion().also { _legalVersion.value = it }
    }
    suspend fun legalHtml(document: LegalDocument) = client.legalHtml(document.path)

    fun accept(version: String) {
        require(version.isNotBlank())
        check(prefs.edit().putString("accepted_legal_version", version).commit())
        _accepted.value = version
    }

    fun defer(version: String) {
        _deferredLegal.value = version
    }

    suspend fun feedback(text: String, contact: String) {
        client.sendFeedback(feedbackBody(text, contact, BuildConfig.VERSION_NAME, android.os.Build.VERSION.RELEASE))
    }

    private companion object {
        const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
    }
}
