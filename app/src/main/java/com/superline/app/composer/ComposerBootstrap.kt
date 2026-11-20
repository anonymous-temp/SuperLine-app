package com.superline.app.composer

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class QuickAction(val id: String, val label: String, val action: Action) {
    sealed interface Action {
        data object Camera : Action
        data class Fill(val text: String) : Action
        data class Send(val text: String) : Action
    }
}

internal fun QuickAction.Action.dispatch(camera: () -> Unit, fill: (String) -> Unit, send: (String) -> Unit) {
    when (this) {
        QuickAction.Action.Camera -> camera()
        is QuickAction.Action.Fill -> fill(text)
        is QuickAction.Action.Send -> send(text)
    }
}

internal data class ComposerBootstrap(
    val medicalEnabled: Boolean,
    val quickActions: List<QuickAction>,
    val uploadUrl: String?,
) {
    companion object {
        private const val PREFS = "superline-installation"
        private const val RECORD = "record"
        private const val CACHE_VERSION = "composer_config"
        private const val MEDICAL = "medical_layer"
        private const val DOCUMENTS = "documents"
        private val defaults = listOf(
            QuickAction("lab_photo", "拍化验单", QuickAction.Action.Camera),
            QuickAction("checkin", "今天打卡", QuickAction.Action.Fill("今天打卡：")),
            QuickAction("booking", "约检查", QuickAction.Action.Fill("帮我约")),
            QuickAction("news", "新进展", QuickAction.Action.Send("最近有什么和我有关的新进展？")),
            QuickAction("trials", "找试验", QuickAction.Action.Send("有没有适合我的临床试验？")),
        )

        fun read(context: Context) = decode(preferences(context).getString(RECORD, null))

        @Composable
        fun observe(): ComposerBootstrap {
            val context = LocalContext.current
            val prefs = remember(context) { preferences(context) }
            var settings by remember(prefs) { mutableStateOf(read(context)) }
            DisposableEffect(prefs) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
                    if (key == RECORD || key == null) settings = decode(source.getString(RECORD, null))
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                settings = decode(prefs.getString(RECORD, null))
                onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            return settings
        }

        private fun preferences(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun decode(raw: String?): ComposerBootstrap {
            val root = record(raw)?.takeIf { it["complete"] == JsonPrimitive(true) }
            val layer = root?.get(MEDICAL) as? JsonObject
            val actions = layer?.get("quick_actions") as? JsonArray
            val valid = actions?.mapNotNull { (it as? JsonObject)?.let(::quickAction) }?.distinctBy { it.id }
            val enabled = layer?.get("enabled") != JsonPrimitive(false)
            return ComposerBootstrap(
                medicalEnabled = enabled,
                quickActions = if (!enabled) emptyList() else valid?.takeIf { it.isNotEmpty() || actions?.isEmpty() == true } ?: defaults,
                uploadUrl = (root?.get(DOCUMENTS) as? JsonObject)?.text("upload_url"),
            )
        }

        // Temporary bootstrap projection until A5 provides these fields.
        fun hasProjection(raw: String?) = record(raw)?.get(CACHE_VERSION) == JsonPrimitive(1)

        fun addToRecord(record: JsonObject, bootstrap: JsonObject?) = JsonObject(buildMap {
            putAll(record)
            put(CACHE_VERSION, JsonPrimitive(1))
            (bootstrap?.get(MEDICAL) as? JsonObject)?.let { layer ->
                put(MEDICAL, JsonObject(layer.filterKeys { it == "enabled" || it == "quick_actions" }))
            }
            (bootstrap?.get(DOCUMENTS) as? JsonObject)?.let { documents ->
                put(DOCUMENTS, JsonObject(documents.filterKeys { it == "upload_url" }))
            }
        })

        private fun quickAction(value: JsonObject): QuickAction? {
            val id = value.text("id") ?: return null
            val label = value.text("label") ?: return null
            val action = when (value.text("action")) {
                "camera" -> QuickAction.Action.Camera
                "fill" -> QuickAction.Action.Fill(value.text("text") ?: return null)
                "send" -> QuickAction.Action.Send(value.text("text") ?: return null)
                else -> return null
            }
            return QuickAction(id, label, action)
        }

        private fun record(raw: String?) = raw?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)
            ?.takeIf { it.isString && it.content.isNotBlank() }?.content
    }
}

internal object MedicalLayer {
    fun isEnabled(context: Context) = ComposerBootstrap.read(context).medicalEnabled
}
