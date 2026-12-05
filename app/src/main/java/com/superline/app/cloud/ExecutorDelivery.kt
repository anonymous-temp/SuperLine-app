package com.superline.app.cloud

import com.superline.app.net.SuperlineHttpError
import com.superline.core.cloud.CloudStep
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** A cursor can advance once this record covers the inbox row. Each later transition is durable before the next call. */
@Serializable
internal data class ExecutorDelivery(
    val errand: String,
    val conversation: String? = null,
    val result: JsonObject? = null,
    val cleaned: Boolean = false,
)

internal suspend fun deliverExecutorStep(
    pending: ExecutorDelivery,
    persist: (ExecutorDelivery?) -> Unit,
    claim: suspend (String) -> CloudStep,
    execute: suspend (CloudStep, String) -> JsonObject,
    recover: suspend (String) -> JsonObject,
    reset: suspend (String) -> Unit,
    finish: suspend (String, JsonObject) -> Unit,
) {
    val errand = pending.errand
    val ready = pending.takeIf { it.result != null } ?: run {
        val (conversation, result) = if (pending.conversation != null) {
            pending.conversation to recover(pending.conversation)
        } else {
            val step = try {
                claim(errand)
            } catch (e: SuperlineHttpError) {
                if (e.status !in setOf(404, 409, 410)) throw e
                persist(null)
                return
            }
            check(step.id == errand)
            val conversation = CLOUD_CONVERSATION_PREFIX + UUID.randomUUID()
            persist(pending.copy(conversation = conversation))
            conversation to execute(step, conversation)
        }
        pending.copy(conversation = conversation, result = result).also(persist)
    }
    if (!ready.cleaned) withContext(NonCancellable) {
        ready.conversation?.let { reset(it) }
        persist(ready.copy(cleaned = true))
    }
    try {
        finish(errand, checkNotNull(ready.result))
    } catch (e: SuperlineHttpError) {
        if (e.status !in setOf(404, 410)) throw e
    }
    persist(null)
}
