package com.superline.app.confirm

import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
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
        alreadyRecorded -> "这天的化验之前记过了，这次没有新内容。"
        items != null -> labResultsWritten(items)
        totalFacts != null -> "记下了 ${totalFacts} 项。"
        else -> "处理好了，但现在看不到记了哪几项。"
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
        // A decline covers only the proposal it was given for: the same photo sent again is read again.
        val declinedBefore = declines.release(owner, digest) { check(decide(it, "decline").wireString("decision") == "decline") }
        val upload = uploadOnce(url, file)
        if (!active()) return null
        val ref = upload.requiredText("proposal_id").also { require(it.length <= 160) }
        when (upload.wireString("decision") ?: upload.wireString("status")) {
            "decline" -> return Proposal.Finished(ref, declineMessage(true))
            "confirm" -> {
                val receipt = receipt(upload) ?: upload.wireString("doc_id")?.let { receipt(readReceipt(it)) }
                return Proposal.Finished(ref, receipt?.display() ?: LabReceipt(null, null, null).display())
            }
            "expired" -> return Proposal.Finished(ref, "这次确认过期了。")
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
            if (declinedBefore) add(RESENT_AFTER_DECLINE)
            add("来自：$sourceName" + (pages?.let { "（${it} 页）" } ?: ""))
            items.forEach {
                val item = it as? JsonObject ?: error("Invalid lab item")
                val writable = item["writable"] == JsonPrimitive(true) && writableCount != 0
                val nameText = if (writable) safeConfirmationText(item.requiredText("name"))
                    else item.detail("name") ?: "没认出名称"
                val value = item.detail("value") ?: if (writable) error("Missing lab value") else "没认出数值"
                add(buildString {
                    append(nameText).append("：").append(value)
                    item.detail("unit")?.let { append(" ").append(it) }
                    item.detail("ref_range")?.let { append("\n参考范围：").append(it) }
                    item.detail("date")?.let { append("\n日期：").append(it) }
                    append("\n").append(
                        if (writable) item.wireString("qualifier")?.let { "会记下（单子上写的是 $value）" } ?: "会记下"
                        else "这项先不记：${item.readOnlyReason()}",
                    )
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
                detail?.let { add("$it\n这项先不记：${(entry as? JsonObject)?.readOnlyReason() ?: UNMAPPED_REASON}") }
            }
            if (!canApprove) add("这张单子上没有能记下的项目。")
        }
        return Proposal.Pending(ref, digest, ConfirmSummary("核对一下化验单", lines, "确认记下", canApprove = canApprove),
            writableRows)
    }

    /**
     * The server keeps recognising after the app's deadline and reuses the finished proposal for the same bytes, so a
     * timed-out or dropped upload is sent once more instead of reported as unrecognised.
     */
    private suspend fun uploadOnce(url: String, file: RequestBody): JsonObject = try {
        client.uploadDocument(url, file)
    } catch (e: SuperlineHttpError) {
        throw e
    } catch (e: java.io.IOException) {
        client.uploadDocument(url, file)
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
        "unknown_point" -> UNMAPPED_REASON
        "unit_missing" -> "单子上没写单位"
        "future_date" -> "抽血日期在今天之后"
        "ambiguous_source_row" -> "单子上有几行都像这一项，没法确认"
        "missing_date" -> "看不出抽血日期"
        "unit_mismatch" -> "单位对不上"
        "unsupported_value" -> "数值的写法认不出"
        "source_row_mismatch" -> "名称和数值不在同一行，没法确认"
        "conflicting_values" -> "单子上数值前后不一致"
        "value_not_in_text" -> "单子上没找到这个数"
        "missing_name" -> "没认出项目名称"
        else -> "没核对上"
    }

    companion object {
        const val RESENT_AFTER_DECLINE = "这张单子之前没记，这次重新认了一遍。"
        const val UNMAPPED_REASON = "还没有这一项的记录位置"
        fun declineMessage(synced: Boolean) =
            if (synced) "好，这张化验单先不记。" else "好，这张化验单先不记。"
    }

    private fun JsonObject.requiredText(key: String) = wireString(key)?.takeIf(String::isNotBlank)
        ?: error("Missing lab field")

    private fun JsonObject.detail(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it == JsonNull }
        ?.content?.takeIf(String::isNotBlank)?.let(::safeConfirmationText)
}
