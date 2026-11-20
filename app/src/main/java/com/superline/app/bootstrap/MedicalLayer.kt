package com.superline.app.bootstrap

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

object MedicalLayer {
    fun isEnabled(context: Context): Boolean {
        val record = context.getSharedPreferences("superline-installation", Context.MODE_PRIVATE)
            .getString("record", null) ?: return true
        return runCatching {
            val root = Json.parseToJsonElement(record) as? JsonObject
            val config = root?.get("config") as? JsonObject
            val layer = config?.get("medical_layer") as? JsonObject
            (layer?.get("enabled") as? JsonPrimitive)?.booleanOrNull
        }.getOrNull() ?: true
    }
}
