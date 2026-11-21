package com.superline.app.confirm

import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import com.superline.core.mcp.ConfirmFeedback
import com.superline.core.mcp.ConfirmKind
import com.superline.core.mcp.ConfirmOperation
import com.superline.core.mcp.bookingTimes
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.mcp.safeConfirmationJson
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.cap.mcp.McpResult
import java.time.OffsetDateTime
import kotlinx.serialization.json.*

internal sealed interface ConfirmSummaryResult {
    data class BookingSubmitted(val result: McpResult) : ConfirmSummaryResult
    data object BookingCancelled : ConfirmSummaryResult
}
internal data class ConfirmSummary(
    val title: String,
    val lines: List<String>,
    val approval: String,
    val bookingItems: JsonArray? = null,
    val canApprove: Boolean = true,
) : ConfirmSummaryResult
internal enum class BookingStatus(val label: String) {
    Pending("待确认"), Submitted("已提交"), Cancelled("已取消"),
}

internal class ConfirmApi(private val client: SuperlineClient) {
    suspend fun summary(operation: ConfirmOperation): ConfirmSummaryResult {
        // Reference formats exclude path separators, whitespace and URL escape characters.
        require(operation.kind.refPattern.matches(operation.ref) && operation.ref !in setOf(".", ".."))
        val data = try {
            client.get("/app/v1/${operation.kind.route}/${operation.ref}")
        } catch (e: SuperlineHttpError) {
            if (operation.kind == ConfirmKind.Proposal && e.status == 410) return ConfirmSummaryResult.BookingCancelled
            throw e
        }
        require(data.wireString(operation.kind.refField) == operation.ref)
        return when (operation.kind) {
            ConfirmKind.Proposal -> booking(data)
            ConfirmKind.Trial -> ConfirmSummary(
                data.requireText("title"),
                listOf("登记号：${operation.ref}", data.requireText("what_happens"), "预计用时约 ${data.minutes("duration_min_est")} 分钟。", "核对结果还需医生判断。"),
                "同意核对",
            )
        }
    }

    suspend fun decide(operation: ConfirmOperation, approved: Boolean): String? =
        client.post("/app/v1/confirm", buildJsonObject {
            put("kind", operation.kind.wireName)
            put("ref", operation.ref)
            put("decision", if (approved) "confirm" else "decline")
        }).wireString("confirm_token")

    companion object {
        fun trialRecovery(result: com.wangzan101.mika.core.cap.mcp.McpResult): TrialRecovery {
            val envelope = com.superline.core.mcp.parseObject(result.text)
            if (result.isError || envelope?.get("ok") != JsonPrimitive(true)) return TrialRecovery.Unknown
            val runs = (envelope["data"] as? JsonObject)?.get("runs") as? JsonArray ?: return TrialRecovery.Unknown
            val status = (runs.firstOrNull() as? JsonObject)?.wireString("status")
            return when {
                runs.isEmpty() || status == "failed" -> TrialRecovery.None
                status in setOf("queued", "running", "done") -> TrialRecovery.Submitted
                else -> TrialRecovery.Unknown
            }
        }
    }

    private fun booking(data: JsonObject): ConfirmSummaryResult {
        when (data.wireString("status")) {
            "submitted" -> {
                val ids = data["booking_ids"] as? JsonArray ?: error("Missing booking IDs")
                require(ids.isNotEmpty() && ids.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() })
                val receipt = buildJsonObject {
                    put("ok", true)
                    put("duplicate", true)
                    putJsonObject("data") {
                        put("proposal_id", data.getValue("proposal_id"))
                        put("status", "submitted")
                        put("booking_ids", ids)
                        bookingTimes(data["items"])?.let { put("items", it) }
                    }
                    put("say", "这份预约已提交。${ConfirmFeedback.Confirmed}")
                }
                return ConfirmSummaryResult.BookingSubmitted(McpResult(safeConfirmationJson(receipt).toString()))
            }
            "cancelled", "declined", "released", "expired" -> return ConfirmSummaryResult.BookingCancelled
            "held" -> Unit
            else -> error("Invalid proposal status")
        }
        if (!OffsetDateTime.parse(data.requireText("expires_at")).isAfter(OffsetDateTime.parse(data.requireText("server_time")))) {
            return ConfirmSummaryResult.BookingCancelled
        }
        val items = (data["items"] as? JsonArray)?.takeIf { it.size in 1..6 } ?: error("Missing booking items")
        val lines = items.map {
            val item = it as? JsonObject ?: error("Invalid booking item")
            val label = item.requireText("label")
            val date = item.requireText("date")
            val time = item.requireText("time")
            val place = item.requireText("place")
            val doctor = item.wireString("doctor_name")?.let { name -> " · ${safeConfirmationText(name)}" }.orEmpty()
            val prep = item.requireText("prep")
            "$label\n$date $time · $place$doctor\n$prep"
        }
        return ConfirmSummary("请确认预约方案", lines + listOf(
            "预计在院用时约 ${data.minutes("total_on_site_min_est")} 分钟。", data.requireText("what_happens"),
        ), "同意并提交", bookingTimes(data["items"]))
    }

    private fun JsonObject.requireText(key: String) =
        wireString(key)?.takeIf { it.isNotBlank() && it.length <= 2400 }?.let(::safeConfirmationText)
            ?: error("Invalid confirmation summary")

    private fun JsonObject.minutes(key: String) =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
            ?.takeIf { it in 1.0..1440.0 }?.let { kotlin.math.ceil(it).toInt() }
            ?: error("Invalid estimated duration")
}
