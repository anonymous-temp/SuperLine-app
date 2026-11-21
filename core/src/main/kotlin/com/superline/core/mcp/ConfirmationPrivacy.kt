package com.superline.core.mcp

import kotlinx.serialization.json.*

val confirmationToken = Regex("cfm_[A-Za-z0-9_-]{32}")
private const val TOKEN_KEY = "confirm_token"

fun JsonObject.wireString(key: String) =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

fun parseObject(text: String) = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

private val modelToolName = Regex("(?i)mcp_[A-Za-z0-9_-]*")
private val partialToolPrefix = Regex("(?i)(?:m|mc|mcp)$")

/** Only apply to visible prose. Tool names in protocol messages remain executable. */
fun visibleToolText(text: String, streaming: Boolean = false): String {
    val safe = modelToolName.replace(text, "相关功能")
    return if (streaming) partialToolPrefix.replace(safe, "") else safe
}

fun safeConfirmationText(text: String) = confirmationToken.replace(text, "[凭证已隐藏]")

fun safeConfirmationJson(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.filterKeys { !it.equals(TOKEN_KEY, ignoreCase = true) }
        .mapKeys { safeConfirmationText(it.key) }.mapValues { safeConfirmationJson(it.value) })
    is JsonArray -> JsonArray(value.map(::safeConfirmationJson))
    is JsonPrimitive -> if (value.isString) JsonPrimitive(safeConfirmationText(value.content)) else value
}

fun withoutConfirmationSchema(schema: JsonObject, ownsRequestId: Boolean = false): JsonObject {
    val hidden = if (ownsRequestId) setOf(TOKEN_KEY, "request_id") else setOf(TOKEN_KEY)
    return JsonObject((safeConfirmationJson(schema) as JsonObject).mapValues { (key, value) ->
        when {
            key == "required" && value is JsonArray ->
                JsonArray(value.filterNot { (it as? JsonPrimitive)?.contentOrNull in hidden })
            key == "properties" && value is JsonObject -> JsonObject(value.filterKeys { it !in hidden })
            else -> value
        }
    })
}
