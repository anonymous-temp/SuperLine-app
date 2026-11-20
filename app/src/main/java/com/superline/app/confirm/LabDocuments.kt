package com.superline.app.confirm

import com.superline.app.net.SuperlineClient
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.mcp.wireString
import com.superline.core.personal.labResultsWritten
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.RequestBody

internal data class LabReceipt(
    val items: Int?,
    val derivedFacts: Int?,
    val totalFacts: Int?,
    val alreadyRecorded: Boolean = false,
) {
    fun display(): String = when {
        alreadyRecorded -> "该采样日的化验已记录，本次没有新增。"
        items != null -> labResultsWritten(items)
        totalFacts != null -> "原回执记录已写入 ${totalFacts} 条事实。"
        else -> "已处理，暂时无法读取原回执。"
    }
}

internal sealed interface LabOutcome {
    data class Written(val receipt: LabReceipt) : LabOutcome
    data object Declined : LabOutcome
    data object Dismissed : LabOutcome
    data object TimedOut : LabOutcome
    data object Unavailable : LabOutcome
}

internal class LabDocuments(
    private val client: SuperlineClient,
    private val declines: LabDeclines,
    private val readReceipt: suspend (String) -> JsonObject? = { null },
) {
    sealed interface Proposal {
        val ref: String
        data class Pending(override val ref: String, val digest: String, val summary: ConfirmSummary, val writableRows: Int) : Proposal
        data class Finished(override val ref: String, val message: String) : Proposal
    }

    internal fun recordDecline(owner: String, digest: String, ref: String) = declines.record(owner, digest, ref)

    internal suspend fun syncDeclines(owner: String, active: () -> Boolean) = declines.flush(owner, active) {
        val result = decide(it, "decline")
        check(result.wireString("decision") == "decline")
    }

    suspend fun recognise(url: String, file: RequestBody, owner: String, digest: String, active: () -> Boolean): Proposal? {
        if (!active()) return null
        declines.find(owner, digest)?.let { return Proposal.Finished(it.ref, declineMessage(it.synced)) }
        val upload = client.uploadDocument(url, file)
        if (!active()) return null
        val ref = upload.requiredText("proposal_id").also { require(it.length <= 160) }
        when (upload.wireString("decision") ?: upload.wireString("status")) {
            "decline" -> return Proposal.Finished(ref, declineMessage(true))
            "confirm" -> {
                val receipt = receipt(upload) ?: upload.wireString("doc_id")?.let { receipt(readReceipt(it)) }
                return Proposal.Finished(ref, receipt?.display() ?: LabReceipt(null, null, null).display())
            }
            "expired" -> return Proposal.Finished(ref, "这份确认已过期。")
        }
        val cardId = upload.requiredText("card_id")
        val card = client.card(cardId)
        if (!active()) return null
        require(card.wireString("card_id") == cardId && card.wireString("type") == "confirm.labs")
        val data = card["data"] as? JsonObject ?: error("Missing lab card data")
        require(data.wireString("proposal_id") == ref)
        val items = data["items"] as? JsonArray ?: error("Missing lab items")
        val source = data["source"] as? JsonObject ?: error("Missing lab source")
        val sourceName = source.requiredText("file_name").let(::safeConfirmationText)
        val pages = (source["pages"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
        val writableCount = when {
            "writable_count" in data -> data.count("writable_count") ?: 0
            "writable_count" in upload -> upload.count("writable_count") ?: 0
            else -> null
        }
        val writableRows = items.count { (it as? JsonObject)?.get("writable") == JsonPrimitive(true) }
        val canApprove = (writableCount ?: writableRows) > 0 && writableRows > 0
        val lines = buildList {
            add("文件：$sourceName" + (pages?.let { " · ${it} 页" } ?: ""))
            items.forEach {
                val item = it as? JsonObject ?: error("Invalid lab item")
                val writable = item["writable"] == JsonPrimitive(true) && writableCount != 0
                val nameText = if (writable) safeConfirmationText(item.requiredText("name"))
                    else item.detail("name") ?: "名称未识别"
                val value = item.detail("value") ?: if (writable) error("Missing lab value") else "数值未识别"
                add(buildString {
                    append(nameText).append("：").append(value)
                    item.detail("unit")?.let { append(" ").append(it) }
                    item.detail("ref_range")?.let { append("\n参考范围：").append(it) }
                    item.detail("date")?.let { append("\n日期：").append(it) }
                    append("\n").append(if (writable) "会写入：已核对并对应到病程项目" else "只展示：${item.readOnlyReason()}")
                })
            }
            val unmatched = (data["unmatched"] as? JsonArray).orEmpty() + (upload["unmatched"] as? JsonArray).orEmpty()
            unmatched.distinct().forEach { entry ->
                val detail = when (entry) {
                    is JsonObject -> listOfNotNull(entry.detail("name"), entry.detail("value"), entry.detail("unit"))
                        .joinToString(" ").takeIf(String::isNotBlank)
                    is JsonPrimitive -> entry.takeUnless { it == JsonNull }?.content?.let(::safeConfirmationText)
                    else -> null
                }
                detail?.let { add("$it\n只展示：${(entry as? JsonObject)?.readOnlyReason() ?: "未对应到病程项目"}") }
            }
            if (!canApprove) add("没有可写入的化验项目。")
        }
        return Proposal.Pending(ref, digest, ConfirmSummary("请确认化验结果", lines, "同意写入", canApprove = canApprove),
            writableRows)
    }

    suspend fun commit(proposal: Proposal.Pending, active: () -> Boolean): LabReceipt {
        require(proposal.summary.canApprove && active())
        return receipt(decide(proposal.ref, "confirm"), expectedItems = proposal.writableRows)
            ?: error("Missing lab receipt")
    }

    private suspend fun decide(ref: String, decision: String) =
        client.post("/app/v1/confirm", buildJsonObject {
            put("kind", "labs")
            put("ref", ref)
            put("decision", decision)
        })

    private fun receipt(result: JsonObject?, expectedItems: Int? = null): LabReceipt? {
        if (result == null) return null
        val receipt = result["receipt"] as? JsonObject ?: return null
        val facts = receipt.count("written")
        val derived = receipt.count("derived_facts")
        // A bare fact count can also represent the lab count when it agrees with the confirmed rows.
        val items = receipt.count("written_items") ?: receipt.count("items_written")
            ?: facts?.takeIf { it == 0 || derived != null }?.minus(derived ?: 0)?.takeIf { it >= 0 }
            ?: facts?.takeIf { it == expectedItems }
        val alreadyRecorded = result.wireString("status") == "already_recorded"
        if (!alreadyRecorded && items == null && facts == null) return null
        return LabReceipt(items, derived, facts, alreadyRecorded)
    }

    private fun JsonObject.count(key: String) = (get(key) as? JsonPrimitive)
        ?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 }

    private fun JsonObject.readOnlyReason() = when (wireString("reason")) {
        "unknown_point" -> "未对应到病程项目"
        "missing_date" -> "无法核对采样日期"
        "unit_mismatch" -> "无法核对单位"
        "unsupported_value" -> "数值格式不支持写入"
        "source_row_mismatch" -> "无法在原件同一行核对"
        "conflicting_values" -> "原件数值有冲突"
        "value_not_in_text" -> "原件中未找到该数值"
        "missing_name" -> "缺少化验项目名称"
        else -> "未通过写入核对"
    }

    companion object {
        fun declineMessage(synced: Boolean) =
            if (synced) "已拒绝这份化验方案，没有写入。" else "已拒绝这份化验方案，联网后会同步。"
    }

    private fun JsonObject.requiredText(key: String) = wireString(key)?.takeIf(String::isNotBlank)
        ?: error("Missing lab field")

    private fun JsonObject.detail(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it == JsonNull }
        ?.content?.takeIf(String::isNotBlank)?.let(::safeConfirmationText)
}
