package com.superline.app.memory

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.mcp.wireString
import com.superline.core.personal.PersonalMemory
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.personal.PersonalMessage
import java.text.Normalizer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal class ServerPersonalMemory(
    private val enabled: () -> Boolean,
    private val owner: () -> String?,
    private val call: suspend (String, JsonObject) -> McpResult,
) : PersonalMemory {
    override suspend fun open(): String {
        if (!enabled()) return disabled
        val data = invoke("mem_open", buildJsonObject {}) ?: return unavailable
        return buildList {
            data.wireString("address_as")?.let { add("称呼：${bounded(it, 80)}") }
            for ((field, label) in listOf("about" to "关于我", "habits" to "我的习惯", "doing" to "我在办的事")) {
                val lines = (data[field] as? JsonArray).orEmpty().take(6).mapNotNull { element ->
                    when (element) {
                        is JsonObject -> element.wireString("text")
                        is JsonPrimitive -> element.contentOrNull?.takeIf { element.isString }
                        else -> null
                    }?.let { bounded(it, 200) }
                }
                if (lines.isNotEmpty()) add("$label：${lines.joinToString("；")}")
            }
            data.wireString("text")?.takeIf { it.isNotBlank() }?.let { add(bounded(it, 1000)) }
        }.joinToString("\n").let { bounded(it, 3000) }
    }

    override suspend fun remember(text: String, users: List<PersonalMessage>): String {
        if (!enabled()) return disabled
        val identity = owner() ?: return unavailable
        val content = bounded(text.trim(), 200)
        if (content.isBlank()) return "要记的内容不能为空。"
        val asked = users.filter {
            it.role == "user" && it.taskId == null && !it.error && explicitRequest.containsMatchIn(it.text) &&
                !negativeRequest.containsMatchIn(it.text)
        }
        if (asked.isEmpty()) return "只有明确要求记住的内容才会存入长期记忆。请单独说明要记哪一项。"
        val requestedContent = preference(content)
        val source = asked.singleOrNull { message ->
            val request = explicitRequest.find(message.text) ?: return@singleOrNull false
            val words = message.text.removeRange(request.range)
            requestedContent.isNotBlank() && preference(words) == requestedContent
        } ?: return clarify
        val quote = safeConfirmationText(source.text)
        if (quote.codePointCount(0, quote.length) > 200) return clarify
        val requestId = UUID.nameUUIDFromBytes("$identity\n${source.id}\n$content".toByteArray())
        val data = invoke("mem_remember", buildJsonObject {
            put("text", content)
            put("source_text", quote)
            put("request_id", "memory-$requestId")
        }) ?: return unavailable
        return when (data.wireString("status")) {
            "remembered" -> data.wireString("line_id")?.takeIf { it.startsWith("mem:") }
                // The line ID is internal; a "pending" ID read as a failure made the model save twice.
                ?.let { "已记住，稍后会出现在“我的记忆”里。" } ?: unavailable
            "not_remembered" -> "这条病程记录需写入账本。请按流程记入账本。"
            else -> unavailable
        }
    }

    override suspend fun recall(query: String): String {
        if (!enabled()) return disabled
        val term = bounded(query.trim(), 120)
        if (term.isBlank()) return "请给出要回想的内容。"
        val data = invoke("mem_recall", buildJsonObject {
            put("query", term)
            put("limit", 8)
        }) ?: return unavailable
        val items = data["items"] as? JsonArray ?: return unavailable
        return items.take(8).mapNotNull { element ->
            (element as? JsonObject)?.wireString("text")?.let { bounded(it, 200) }
        }.joinToString("\n").ifBlank { "没有找到相关的记忆。" }
    }

    private suspend fun invoke(name: String, args: JsonObject): JsonObject? {
        if (!enabled() || owner() == null) return null
        return try {
            val response = call(name, args)
            val root = parseObject(response.text)
            if (response.isError || root?.get("ok") != JsonPrimitive(true)) null
            else root["data"] as? JsonObject
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
    }

    private fun bounded(text: String, limit: Int): String {
        val clean = safeConfirmationText(text)
        val count = clean.codePointCount(0, clean.length).coerceAtMost(limit)
        return clean.substring(0, clean.offsetByCodePoints(0, count))
    }

    private fun preference(words: String): String =
        Normalizer.normalize(safeConfirmationText(words), Normalizer.Form.NFKC)
            .trim { it.isWhitespace() || it in "，,。.!！：:；;「」“”" }
            .removePrefix("请").removePrefix("我").removePrefix("以后").trim()
            .replace("都约", "约")

    private companion object {
        const val clarify = "待记内容与本轮明确要求无法核对，请先向患者澄清要记住什么。"
        const val unavailable = "现在取不到长期记忆，请稍后再试。"
        const val disabled = "长期记忆已关闭，可在记忆与技能里开启。"
        val explicitRequest = Regex("帮我记(?:住|一下|下来)?|记住|记一下|记下来|别忘|\\bremember\\b", RegexOption.IGNORE_CASE)
        val negativeRequest = Regex("(不要|别|不用|无需)[^，。！？\\n]{0,5}记(?:住|一下|下来)?|\\b(don't|do not) remember\\b", RegexOption.IGNORE_CASE)
    }
}
