package com.superline.app.bootstrap

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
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
    @SerialName("medical_layer") val medicalLayer: MedicalLayerConfig? = null,
) {
    @Serializable data class MedicalLayerConfig(val enabled: Boolean = true, val persona: String? = null)
    @Serializable data class Patient(val id: String, val alias: String)
    @Serializable data class Assistant(val personaPrompt: String, val greeting: String? = null)
    @Serializable data class Model(val baseUrl: String, val main: String, val options: List<String>)
    @Serializable data class Mcp(val url: String, val allowLocalHttp: Boolean, val trustReadonly: Boolean)
    @Serializable data class Pages(val trajectory: String, val memory: String, val foryou: String)

    internal val personalPersona: String get() = medicalLayer?.persona?.takeIf(String::isNotBlank) ?: assistant.personaPrompt

    internal fun openingGreeting(): String = assistant.greeting
        ?: "${patient.alias}，我是小茵。记打卡和化验、约检查、记住您的习惯、看看适合您的新进展，都可以跟我说。"
}

@Serializable
data class ServerDate(val today: String, val serverTime: String) {
    init {
        val time = OffsetDateTime.parse(serverTime)
        require(serverTime.endsWith("+08:00") && time.offset == ZoneOffset.ofHours(8))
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
