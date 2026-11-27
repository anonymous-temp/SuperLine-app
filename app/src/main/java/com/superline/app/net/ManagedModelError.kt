package com.superline.app.net

import com.wangzan101.mika.core.model.ModelError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private const val DAILY_BUDGET_CODE = "daily_budget_exhausted"

internal fun managedDailyBudget(status: Int, body: String): ModelError.ManagedDailyBudgetExhausted? {
    if (status != 429) return null
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
    val error = root["error"] as? JsonObject ?: return null
    if (error["code"] != JsonPrimitive(DAILY_BUDGET_CODE)) return null
    val message = (error["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { it.isNotBlank() && it.length <= 512 } ?: return null
    return ModelError.ManagedDailyBudgetExhausted(message)
}

internal fun ModelError.ManagedDailyBudgetExhausted.proxyBody() = buildJsonObject {
    putJsonObject("error") {
        put("code", DAILY_BUDGET_CODE)
        put("message", userMessage)
    }
}.toString()
