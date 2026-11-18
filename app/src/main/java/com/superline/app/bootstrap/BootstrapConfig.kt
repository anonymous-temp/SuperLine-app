package com.superline.app.bootstrap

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
) {
    @Serializable data class Patient(val id: String, val alias: String)
    @Serializable data class Assistant(val personaPrompt: String)
    @Serializable data class Model(val baseUrl: String, val main: String, val options: List<String>)
    @Serializable data class Mcp(val url: String, val allowLocalHttp: Boolean, val trustReadonly: Boolean)
    @Serializable data class Pages(val trajectory: String, val memory: String, val foryou: String)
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
