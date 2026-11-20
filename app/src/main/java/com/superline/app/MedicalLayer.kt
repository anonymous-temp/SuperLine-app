package com.superline.app

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal object MedicalLayer {
    fun isEnabled(context: Context): Boolean {
        val record = context.getSharedPreferences("superline-installation", Context.MODE_PRIVATE)
            .getString("record", null)
        return isEnabled(readRecord(record))
    }

    fun isEnabled(record: JsonObject?): Boolean {
        val complete = record?.takeIf { it["complete"] == JsonPrimitive(true) }
        val config = complete?.get("config") as? JsonObject
        // Older A7 installs only stored the switch in the composer projection.
        val layer = (config?.get("medical_layer") as? JsonObject)
            ?: (complete?.get("medical_layer") as? JsonObject)
        return (layer?.get("enabled") as? JsonPrimitive)?.booleanOrNull ?: true
    }

    fun readRecord(raw: String?): JsonObject? = raw?.let {
        runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull()
    }
}
