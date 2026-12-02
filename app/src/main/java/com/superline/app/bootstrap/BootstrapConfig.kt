package com.superline.app.bootstrap

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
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
    val apiBase: String? = null,
    // superline: Cloud errands (docs/design/cloud-local-phones.md). `executor` is set by the server for a cloud phone's
    // service account only (never by the person); `cloudErrands` offers the cloud to a person's build.
    val executor: ExecutorConfig? = null,
    val cloudErrands: CloudErrandsConfig? = null,
) {
    @Serializable data class Patient(val id: String, val alias: String)
    @Serializable data class Assistant(val personaPrompt: String, val greeting: String? = null)
    // superline: `vision` is the server's word on whether the managed model takes screenshots (absent means no).
    @Serializable data class Model(val baseUrl: String, val main: String, val options: List<String>, val vision: Boolean = false)
    @Serializable data class Mcp(val url: String, val allowLocalHttp: Boolean, val trustReadonly: Boolean)
    @Serializable data class Pages(val trajectory: String, val memory: String, val foryou: String)

    internal val personalPersona: String get() = medicalLayer?.persona?.takeIf(String::isNotBlank) ?: assistant.personaPrompt

    internal fun openingGreeting(): String = assistant.greeting
        ?: "${patient.alias}，我是 SuperLine。今天感觉怎么样？"
}

/** superline: This installation is a cloud phone executor; [frame] is how its screen is sent while someone watches. */
@Serializable data class ExecutorConfig(
    val label: String = "",
    val frame: Frame = Frame(),
) {
    @Serializable data class Frame(
        @kotlinx.serialization.SerialName("interval_ms") val intervalMs: Long = 1000,
        @kotlinx.serialization.SerialName("max_edge") val maxEdge: Int = 480,
        val quality: Int = 50,
    )
}

/** superline: The server offers cloud errands to this build. */
@Serializable data class CloudErrandsConfig(val enabled: Boolean = false)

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
    val config = fields.getValue("config").jsonObject
    val projectedLayer = fields["medical_layer"] as? JsonObject
    val legacyLayer = config["medical_layer"] as? JsonObject
    val migrated = JsonObject(config + buildMap {
        if (legacyLayer != null || projectedLayer != null) {
            val typedLayer = (config["medicalLayer"] as? JsonObject) ?: legacyLayer
            val medical = buildMap {
                // MA3 fetched the snapshot at this route before a typed URL was available.
                if (legacyLayer != null) put("snapshot_url", JsonPrimitive("/app/v1/snapshot"))
                putAll(projectedLayer.orEmpty())
                putAll(typedLayer.orEmpty())
            }
            put("medicalLayer", recordJson.encodeToJsonElement(MedicalLayerConfig.serializer(), decodeMedicalLayer(JsonObject(medical))))
        }
        // A8 and A7 stored these extensions beside the typed configuration.
        for (key in listOf("voice", "documents")) {
            if (config[key] == null || config[key] == JsonNull) fields[key]?.let { put(key, it) }
        }
    })
    return recordJson.decodeFromJsonElement(JsonObject(fields + ("config" to migrated)))
}

/** Missing or unusable actions use the v1 defaults. An explicit empty list stays empty. */
internal fun decodeMedicalLayer(wire: JsonObject): MedicalLayerConfig {
    val actions = (wire["quick_actions"] as? JsonArray)?.let { list ->
        list.mapNotNull { item ->
            runCatching { recordJson.decodeFromJsonElement<QuickAction>(item) }.getOrNull()?.takeIf(QuickAction::valid)
        }.distinctBy(QuickAction::id).takeIf { it.isNotEmpty() || list.isEmpty() }
    }
    val layer = recordJson.decodeFromJsonElement<MedicalLayerConfig>(JsonObject(wire - "quick_actions"))
    return actions?.let { layer.copy(quickActions = it) } ?: layer
}

internal fun encodeBootstrapRecord(record: BootstrapRecord): String =
    recordJson.encodeToString(BootstrapRecord.serializer(), record)
