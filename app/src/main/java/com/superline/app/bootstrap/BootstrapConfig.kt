package com.superline.app.bootstrap

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Serializable
data class BootstrapConfig(
    val patient: Patient,
    val assistant: Assistant,
    val model: Model,
    val mcp: Mcp,
    val pages: Pages,
    val clock: ServerDate,
    val version: Int = 1,
    val medicalLayer: MedicalLayerConfig? = null,
    val voice: ManagedVoice? = null,
    val documents: ManagedDocuments? = null,
) {
    @Serializable data class Patient(val id: String, val alias: String)
    @Serializable data class Assistant(val personaPrompt: String, val greeting: String? = null)
    @Serializable data class Model(val baseUrl: String, val main: String, val options: List<String>)
    @Serializable data class Mcp(val url: String, val allowLocalHttp: Boolean, val trustReadonly: Boolean)
    @Serializable data class Pages(val trajectory: String, val memory: String, val foryou: String)

    internal fun openingGreeting(): String = assistant.greeting
        ?: "${patient.alias}，我是小茵。记打卡和化验、约检查、记住您的习惯、看看适合您的新进展，都可以跟我说。"
}

@Serializable
data class ServerDate(
    val today: String,
    val serverTime: String,
    val mode: String? = null,
    val tz: String? = null,
) {
    init {
        val time = OffsetDateTime.parse(serverTime)
        val zone = tz?.let(java.time.ZoneId::of) ?: ZoneOffset.ofHours(8)
        require(time.offset == zone.rules.getOffset(time.toInstant()))
        require(LocalDate.parse(today) == time.toLocalDate() && today == time.toLocalDate().toString())
    }
}

@Serializable
data class BootstrapRecord(
    val scope: String,
    val config: BootstrapConfig,
    val complete: Boolean,
    val version: Int = 1,
)

private val recordJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal fun decodeBootstrapRecord(raw: String): BootstrapRecord {
    val fields = recordJson.parseToJsonElement(raw).jsonObject
    val record = recordJson.decodeFromJsonElement<BootstrapRecord>(fields)
    // Migrate the A8 bridge, which wrote two voice fields beside the typed configuration.
    val bridge = fields["voice"] as? JsonObject
    return if (record.config.voice != null || bridge == null) record else record.copy(
        config = record.config.copy(voice = recordJson.decodeFromJsonElement<ManagedVoice>(bridge)),
    )
}

internal fun encodeBootstrapRecord(record: BootstrapRecord): String =
    recordJson.encodeToString(BootstrapRecord.serializer(), record)
