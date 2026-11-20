package com.superline.app.confirm

import com.superline.app.net.SuperlineClient
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.mcp.wireString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.RequestBody

internal sealed interface LabOutcome {
    data class Written(val count: Int) : LabOutcome
    data object Declined : LabOutcome
    data object TimedOut : LabOutcome
    data object Unavailable : LabOutcome
}

/** Only the foreground confirmation coordinator can call the commit callback supplied by the composer. */
internal class LabDocuments(private val client: SuperlineClient) {
    internal data class Proposal(val ref: String, val summary: ConfirmSummary)

    suspend fun recognise(url: String, name: String, file: RequestBody): Proposal {
        val upload = client.uploadDocument(url, name, file)
        val ref = upload.requiredText("proposal_id").also { require(it.length <= 160) }
        val cardId = upload.requiredText("card_id")
        val card = client.card(cardId)
        require(card.wireString("card_id") == cardId && card.wireString("type") == "confirm.labs")
        val data = card["data"] as? JsonObject ?: error("Missing lab card data")
        require(data.wireString("proposal_id") == ref)
        val items = data["items"] as? JsonArray ?: error("Missing lab items")
        val source = data["source"] as? JsonObject ?: error("Missing lab source")
        val sourceName = source.requiredText("file_name").let(::safeConfirmationText)
        val pages = (source["pages"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
        val lines = buildList {
            add("文件：$sourceName" + (pages?.let { " · ${it} 页" } ?: ""))
            items.forEach {
                val item = it as? JsonObject ?: error("Invalid lab item")
                val nameText = safeConfirmationText(item.requiredText("name"))
                val value = item.detail("value") ?: error("Missing lab value")
                add(buildString {
                    append(nameText).append("：").append(value)
                    item.detail("unit")?.let { append(" ").append(it) }
                    item.detail("ref_range")?.let { append("\n参考范围：").append(it) }
                    item.detail("date")?.let { append("\n日期：").append(it) }
                })
            }
            val unmatched = (data["unmatched"] as? JsonArray) ?: (upload["unmatched"] as? JsonArray)
            unmatched.orEmpty().forEach { entry ->
                val detail = when (entry) {
                    is JsonObject -> listOfNotNull(entry.detail("name"), entry.detail("value"), entry.detail("unit"))
                        .joinToString(" ").takeIf(String::isNotBlank)
                    is JsonPrimitive -> entry.takeUnless { it == JsonNull }?.content?.let(::safeConfirmationText)
                    else -> null
                }
                detail?.let { add("未对应到病程项目：$it") }
            }
            if (items.isEmpty()) add("没有可写入的化验项目。")
        }
        return Proposal(ref, ConfirmSummary("请确认化验结果", lines, "同意写入", canApprove = items.isNotEmpty()))
    }

    suspend fun commit(proposal: Proposal): Int {
        require(proposal.summary.canApprove)
        val result = client.post("/app/v1/confirm", buildJsonObject {
            put("kind", "labs")
            put("ref", proposal.ref)
            put("decision", "confirm")
        })
        val receipt = result["receipt"] as? JsonObject ?: error("Missing lab receipt")
        return (receipt["written"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 }
            ?: error("Invalid lab receipt")
    }

    private fun JsonObject.requiredText(key: String) = wireString(key)?.takeIf(String::isNotBlank)
        ?: error("Missing lab field")

    private fun JsonObject.detail(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it == JsonNull }
        ?.content?.takeIf(String::isNotBlank)?.let(::safeConfirmationText)
}
