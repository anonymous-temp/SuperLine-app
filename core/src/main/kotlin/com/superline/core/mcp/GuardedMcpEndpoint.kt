package com.superline.core.mcp

import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.cap.mcp.McpEndpoint
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.superline.core.personal.ActionDispatch
import java.io.Closeable
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

data class ConfirmRun(val runId: String, val conversationId: String)
private class ConfirmInvocation(val run: ConfirmRun?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ConfirmInvocation>
}

suspend fun <T> withManagedInvocation(run: ConfirmRun?, origin: Origin, block: suspend () -> T): T =
    withContext(ConfirmInvocation(run.takeIf { origin is Origin.Model })) { block() }

private class ConfirmTask(val run: ConfirmRun?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ConfirmTask>
}

suspend fun <T> withConfirmRun(run: ConfirmRun?, block: suspend () -> T): T =
    if (run == null && coroutineContext[ConfirmTask] == null) block()
    else withContext(ConfirmTask(run)) { block() }

suspend fun <T> withManagedAction(origin: Origin, autonomous: Boolean, block: suspend () -> T): T {
    val current = coroutineContext[ConfirmTask] ?: return block()
    return withManagedInvocation(current.run.takeUnless { autonomous }, origin, block)
}

enum class ConfirmKind(val wireName: String, val refField: String, val route: String, val refPattern: Regex) {
    Proposal("proposal", "proposal_id", "proposals", Regex("prop_[0-9a-f]{12}")),
    Trial("trial", "trial_id", "consents", Regex("[A-Za-z0-9_.:-]{1,80}")),
}

data class ConfirmOperation(val kind: ConfirmKind, val ref: String, val suggestedRequestId: String)

sealed interface ConfirmGrant {
    class Approved(
        val token: String,
        val requestId: String? = null,
        val checkSubmitted: suspend () -> Boolean = { false },
        val recoverBooking: suspend () -> McpResult? = { null },
        val bookingItems: JsonArray? = null,
        val finished: (McpResult?) -> Unit = {},
    ) : ConfirmGrant
    class Submitted(val result: McpResult) : ConfirmGrant
    data object Declined : ConfirmGrant
    data object Closed : ConfirmGrant
    class Blocked(val feedback: String) : ConfirmGrant
}

class GuardedMcpEndpoint(
    private val raw: McpEndpoint,
    private val allowTool: (String) -> Boolean = { true },
    private val afterWrite: () -> Unit = {},
    private val onResult: suspend (String, McpResult) -> Unit = { _, _ -> },
    private val approve: suspend (ConfirmRun, ConfirmOperation) -> ConfirmGrant,
) : McpEndpoint by raw, Closeable {
    private val catalogue = raw.tools().groupBy { it.name }

    override fun tools() = raw.tools().filter { allowTool(it.name) }.map { tool ->
        if (tool.name in protected || tool.annotations.superlineConfirm != null) tool.copy(
            inputSchema = withoutConfirmationSchema(tool.inputSchema, ownsRequestId = tool.name in protected),
        ) else tool
    }

    override suspend fun call(name: String, arguments: JsonObject): McpResult {
        if (!allowTool(name)) return failure("这项操作当前不可用。")
        val annotation = catalogue[name]?.singleOrNull()?.annotations
        if (annotation == null || annotation.malformedRisk) {
            return failure("暂时无法确认这项操作，请重新同步后再试。")
        }
        val kind = protected[name]
        if (kind == null && annotation.superlineConfirm != true) {
            val result = try {
                raw.call(name, safeConfirmationJson(arguments) as JsonObject)
            } finally {
                if (annotation.readOnlyHint != true) afterWrite()
            }
            coroutineContext.ensureActive()
            if (!allowTool(name)) return failure("这项操作当前不可用。")
            val text = (result.structuredContent ?: parseObject(result.text))
                ?.let { safeConfirmationJson(it).toString() } ?: safeConfirmationText(result.text)
            return McpResult(text, result.isError, result.costUnits, transportFailure = result.transportFailure)
                .also { onResult(name, it) }
        }
        if (kind == null || annotation.superlineConfirm != true || annotation.readOnlyHint == true) {
            return failure("暂时无法确认这项操作，请重新同步后再试。")
        }
        val run = coroutineContext[ConfirmInvocation]?.run
            ?: return failure(ConfirmFeedback.NoCard)
        val ref = arguments.wireString(kind.refField)?.takeIf(kind.refPattern::matches)
            ?: return failure("确认项目编号有误。")
        val dispatch = coroutineContext[ActionDispatch]
        val requestId = dispatch?.requestId ?: if (kind == ConfirmKind.Proposal) "confirm-$ref" else "confirm-" + UUID.randomUUID()
        val force = kind == ConfirmKind.Trial && arguments["force"] == JsonPrimitive(true)
        val supportsRerun = kind == ConfirmKind.Trial &&
            (catalogue[name]?.singleOrNull()?.inputSchema?.get("properties") as? JsonObject)?.containsKey("force") == true
        if (force && !supportsRerun) return failure(ConfirmFeedback.NotAccepted)
        if (kind == ConfirmKind.Trial && (supportsRerun || dispatch != null)) {
            // The tokenless start may return a current result before consent is needed.
            val probe = withTimeoutOrNull(20_000) {
                raw.call(name, buildJsonObject {
                    put("trial_id", ref)
                    put("request_id", "probe-$requestId")
                    if (force) put("force", true)
                })
            } ?: return failure(ConfirmFeedback.Unverified)
            coroutineContext.ensureActive()
            if (!allowTool(name)) return failure(ConfirmFeedback.NoCard)
            val envelope = probe.structuredContent ?: parseObject(probe.text) ?: return failure(ConfirmFeedback.Unverified)
            val data = envelope["data"] as? JsonObject
            val needsConsent = if (!probe.isError && envelope["ok"] == JsonPrimitive(true)) {
                if (data?.wireString("trial_id") != ref) return failure(ConfirmFeedback.Unverified)
                data.wireString("status") == "awaiting_confirmation"
            } else (envelope["error"] as? JsonObject)?.wireString("code") == "confirm_required"
            if (!needsConsent) return McpResult(safeConfirmationJson(envelope).toString(), probe.isError,
                probe.costUnits, transportFailure = probe.transportFailure)
        }
        val operation = ConfirmOperation(kind, ref, requestId)
        val grant = when (val decision = approve(run, operation)) {
            is ConfirmGrant.Approved -> decision
            is ConfirmGrant.Submitted -> return decision.result
            ConfirmGrant.Declined -> {
                val message = ConfirmFeedback.declined(kind)
                return if (kind == ConfirmKind.Proposal) cancelledBooking(ref, message) else failure(message)
            }
            ConfirmGrant.Closed -> return cancelledBooking(ref, ConfirmFeedback.Closed)
            is ConfirmGrant.Blocked -> return failure(decision.feedback)
        }
        var receipt: McpResult? = null
        try {
            coroutineContext.ensureActive()
            if (!allowTool(name)) return failure(ConfirmFeedback.NoCard)
            if (!confirmationToken.matches(grant.token)) return failure(ConfirmFeedback.Invalid)
            // Only the transport gets this object. The caller's arguments are untouched.
            val actualId = grant.requestId ?: operation.suggestedRequestId
            dispatch?.recordActualId?.invoke(actualId)
            val result = withTimeoutOrNull(20_000) {
                raw.call(name, buildJsonObject {
                    put(kind.refField, ref)
                    put("request_id", actualId)
                    put("confirm_token", grant.token)
                    if (force) put("force", true)
                })
            } ?: McpResult("", isError = true, transportFailure = true)
            coroutineContext.ensureActive()
            if (!allowTool(name)) return failure(ConfirmFeedback.NoCard)
            val envelope = result.structuredContent ?: parseObject(result.text)
            if (result.isError || envelope?.get("ok") != JsonPrimitive(true)) {
                val feedback = when ((envelope?.get("error") as? JsonObject)?.wireString("code")) {
                    "confirm_required", "confirm_invalid", "confirm_expired" ->
                        failure(ConfirmFeedback.Invalid)
                    "not_found", "invalid_argument", "unavailable", "rate_limited" ->
                        failure(ConfirmFeedback.NotAccepted)
                    else -> {
                        val recovered = try {
                            withTimeoutOrNull(10_000) {
                                if (kind == ConfirmKind.Proposal) grant.recoverBooking()
                                else if (grant.checkSubmitted()) failure(ConfirmFeedback.TrialStarted)
                                else null
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        receipt = if (kind == ConfirmKind.Proposal && recovered != null) {
                            val data = parseObject(recovered.text)
                            data?.let { McpResult(bookingReceipt(it, ref, grant.bookingItems), costUnits = recovered.costUnits) }
                        } else recovered
                        receipt ?: failure(ConfirmFeedback.Unverified)
                    }
                }
                // Retire the broken session, even if status lookup recovered the receipt.
                return feedback.copy(transportFailure = result.transportFailure)
            }
            if (kind == ConfirmKind.Trial && (envelope["data"] as? JsonObject)?.wireString("status") == "awaiting_confirmation")
                return failure(ConfirmFeedback.Unverified)
            val allowed = setOf("ok", "server_time", "today", "as_of", "data", "say", "card", "cards", "warnings", "duplicate")
            val fields = JsonObject(envelope.filterKeys { it in allowed })
            val safe = if (kind == ConfirmKind.Proposal) bookingReceipt(fields, ref, grant.bookingItems)
                else confirmedReceipt(fields)
            return McpResult(safe, costUnits = result.costUnits).also { receipt = it }
        } finally {
            afterWrite()
            grant.finished(receipt)
        }
    }

    override fun close() { (raw as? Closeable)?.close() }

    private fun failure(text: String) = McpResult(text, isError = true)

    private fun bookingReceipt(envelope: JsonObject, ref: String, approvedItems: JsonArray?): String {
        val data = envelope["data"] as? JsonObject ?: JsonObject(emptyMap())
        // A conflicting business receipt must never be upgraded by the native confirmation wrapper.
        if (data["proposal_id"] != null && data.wireString("proposal_id") != ref ||
            data["status"] != null && data.wireString("status") != "submitted") {
            return confirmedReceipt(envelope)
        }
        val outcome = buildJsonObject {
            put("proposal_id", ref)
            put("status", "submitted")
            val items = bookingTimes(data["items"]) ?: approvedItems
            if (items != null) put("items", items)
            data["booking_ids"]?.let { put("booking_ids", it) }
            for ((key, value) in data) {
                if (key !in setOf("proposal_id", "status", "items", "booking_ids")) put(key, value)
            }
        }
        return confirmedReceipt(JsonObject(envelope + ("data" to outcome)))
    }

    private fun confirmedReceipt(envelope: JsonObject): String {
        val say = envelope.wireString("say").orEmpty()
        val message = when {
            say.isBlank() -> ConfirmFeedback.Confirmed
            ConfirmFeedback.Confirmed in say -> say
            else -> "$say\n${ConfirmFeedback.Confirmed}"
        }
        return safeConfirmationJson(JsonObject(envelope + ("say" to JsonPrimitive(message)))).toString()
    }

    private fun cancelledBooking(ref: String, message: String) = McpResult(buildJsonObject {
        put("ok", false)
        putJsonObject("data") {
            put("proposal_id", ref)
            put("status", "cancelled")
        }
        putJsonObject("error") {
            put("code", "booking_cancelled")
            put("message", message)
        }
    }.toString(), isError = true)

    private companion object {
        val protected = mapOf("booking_submit" to ConfirmKind.Proposal, "trial_match_start" to ConfirmKind.Trial)
    }
}

/** Keep only the appointment fields needed to identify a scheduled slot. */
fun bookingTimes(value: JsonElement?): JsonArray? {
    val items = (value as? JsonArray)?.takeIf { it.size in 1..6 } ?: return null
    return JsonArray(items.map { element ->
        val item = element as? JsonObject ?: return null
        val date = item.wireString("date")?.takeIf { it.isNotBlank() && it.length <= 32 } ?: return null
        val time = item.wireString("time")?.takeIf { it.isNotBlank() && it.length <= 32 } ?: return null
        buildJsonObject {
            put("date", date)
            put("time", time)
            item.wireString("label")?.take(120)?.let { put("label", it) }
        }
    })
}
