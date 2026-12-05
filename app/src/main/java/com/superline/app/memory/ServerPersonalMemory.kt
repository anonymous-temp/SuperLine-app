package com.superline.app.memory

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.mcp.wireString
import com.superline.core.personal.MemoryChange
import com.superline.core.personal.MemoryStage
import com.superline.core.personal.MemoryWrite
import com.superline.core.personal.PersonalMemory
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.personal.PersonalMessage
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal class ServerPersonalMemory(
    private val enabled: () -> Boolean,
    private val owner: () -> String?,
    private val call: suspend (String, JsonObject) -> McpResult,
) : PersonalMemory {
    override val available: Boolean get() = enabled()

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

    override suspend fun remember(text: String, users: List<PersonalMessage>): String = write(text, users).message

    override suspend fun write(
        text: String, users: List<PersonalMessage>, requestId: String?, addressAs: String?, category: String?,
    ): MemoryWrite {
        if (!enabled()) return MemoryWrite(MemoryStage.Disabled, disabled)
        val identity = owner() ?: return MemoryWrite(MemoryStage.Unavailable, unavailable)
        val content = bounded(text.trim(), 200)
        if (content.isBlank()) return MemoryWrite(MemoryStage.Clarify, "没听出要记什么。")
        // What to remember, and whether the patient asked for it, is the model's call (it calls remember with the
        // line). The app only attaches the patient's own recent words as the source; the service validates the rest.
        val said = users.filter { it.role == "user" && it.taskId == null && !it.error }.takeLast(2)
        val source = said.lastOrNull() ?: return MemoryWrite(MemoryStage.Clarify, "你想让我记哪件事？")
        // The service bounds source_text at 200 code points: the last two messages when they fit, else the latest one.
        val both = safeConfirmationText(said.joinToString("\n") { it.text.trim() }.trim())
        val quote = if (both.codePointCount(0, both.length) <= 200) both else bounded(source.text.trim(), 200)
        val legacyId = UUID.nameUUIDFromBytes("$identity\n${source.id}\n$content".toByteArray())
        if (!enabled() || owner() != identity) return MemoryWrite(MemoryStage.Unavailable, unavailable)
        val arguments = buildJsonObject {
            put("text", content)
            put("source_text", quote)
            addressAs?.let { put("address_as", it) }
            category?.let { put("category", it) }
            put("request_id", requestId ?: "memory-$legacyId")
        }
        val result = try {
            call("mem_remember", arguments)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val envelope = result?.let { it.structuredContent ?: parseObject(it.text) }
        val data = envelope?.get("data") as? JsonObject
        if (owner() != identity || result == null || result.transportFailure || envelope == null)
            return MemoryWrite(MemoryStage.Unknown, "说不准记上没有。")
        if (result.isError || envelope["ok"] != JsonPrimitive(true)) return MemoryWrite(MemoryStage.Unavailable, unavailable)
        if (data == null) return MemoryWrite(MemoryStage.Unknown, "说不准记上没有。")
        return when (data.wireString("status")) {
            "saving" -> MemoryWrite(MemoryStage.Saving, "正在记：$content。")
            "remembered" -> {
                val ref = data.wireString("line_id")?.takeIf { it.startsWith("mem:") && it.length > 4 }
                    ?: return MemoryWrite(MemoryStage.Unknown, "说不准记上没有。")
                when {
                    data["pending"] == JsonPrimitive(true) || "pending" in ref ->
                        MemoryWrite(MemoryStage.PendingSync, "记下了：$content。", ref)
                    data["readable"] == JsonPrimitive(true) || requestId != null && owner() == identity &&
                        confirmedReadable(ref, content) ->
                        MemoryWrite(MemoryStage.Readable, "记下了：$content。", ref)
                    else -> MemoryWrite(MemoryStage.Accepted, "记下了：$content。", ref)
                }
            }
            "not_remembered" -> MemoryWrite(MemoryStage.NotRemembered, "这是身体情况上的事，没放进记忆。")
            else -> MemoryWrite(MemoryStage.Unknown, "说不准记上没有。")
        }
    }

    override suspend fun forget(text: String, requestId: String?): MemoryChange {
        if (!enabled()) return MemoryChange("disabled")
        val topic = bounded(text.trim(), 200)
        if (topic.isBlank()) return MemoryChange("not_found")
        return change("mem_forget", buildJsonObject {
            put("text", topic)
            put("request_id", requestId ?: "forget-${UUID.nameUUIDFromBytes(topic.toByteArray())}")
        })
    }

    override suspend fun update(
        text: String, oldValue: String?, newValue: String, newText: String, source: String, requestId: String?,
    ): MemoryChange {
        if (!enabled()) return MemoryChange("disabled")
        val topic = bounded(text.trim(), 200)
        val value = bounded(newValue.trim(), 100)
        if (topic.isBlank() || value.isBlank()) return MemoryChange("not_found")
        return change("mem_update", buildJsonObject {
            put("text", topic)
            oldValue?.takeIf { it.isNotBlank() }?.let { put("old_value", bounded(it.trim(), 100)) }
            put("new_value", value)
            newText.takeIf { it.isNotBlank() }?.let { put("new_text", bounded(it.trim(), 200)) }
            source.takeIf { it.isNotBlank() }?.let { put("source_text", bounded(it.trim(), 200)) }
            put("request_id", requestId ?: "update-${UUID.nameUUIDFromBytes((topic + value).toByteArray())}")
        })
    }

    /** One write call and its receipt: nothing but the service's own status counts as done. */
    private suspend fun change(tool: String, arguments: JsonObject): MemoryChange {
        val identity = owner() ?: return MemoryChange("unavailable")
        val result = try {
            call(tool, arguments)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (owner() != identity) return MemoryChange("unavailable")
        val envelope = result?.let { it.structuredContent ?: parseObject(it.text) }
        if (result == null || result.transportFailure || envelope == null) return MemoryChange("unknown")
        if (result.isError || envelope["ok"] != JsonPrimitive(true)) {
            val code = (envelope["error"] as? JsonObject)?.wireString("code")
            return MemoryChange(if (code == "not_found") "not_found" else "unavailable")
        }
        val data = envelope["data"] as? JsonObject ?: return MemoryChange("unknown")
        return when (val status = data.wireString("status")) {
            "forgotten", "updated" -> MemoryChange(status, data.wireString("text")?.let { bounded(it, 200) },
                data.wireString("original")?.let { bounded(it, 200) },
                previous = data.wireString("old_text")?.let { bounded(it, 200) })
            "unchanged" -> MemoryChange(status, data.wireString("text")?.let { bounded(it, 200) })
            "ambiguous" -> MemoryChange(status, candidates = (data["candidates"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonObject)?.wireString("text")?.let { t -> "「${bounded(t, 40)}」" } }.take(4))
            else -> MemoryChange("unknown")
        }
    }

    private suspend fun confirmedReadable(ref: String, text: String): Boolean {
        val data = invoke("mem_recall", buildJsonObject { put("query", text.take(120)); put("limit", 8) })
        return (data?.get("items") as? JsonArray).orEmpty().any {
            it is JsonObject && it.wireString("line_id") == ref && it.wireString("text") == text
        }
    }

    override suspend fun recall(query: String): String {
        if (!enabled()) return disabled
        val term = bounded(query.trim(), 120)
        if (term.isBlank()) return "你想让我想哪件事？"
        val receipt = envelope("mem_recall", buildJsonObject {
            put("query", term)
            put("limit", 8)
        }) ?: return unavailable
        return recalled(receipt) ?: unavailable
    }

    /** What the recall found, as the lines the service returned. A truncated or malformed receipt is not an answer. */
    private fun recalled(envelope: JsonObject): String? {
        val data = envelope["data"] as? JsonObject ?: return null
        if (data["truncated"] == JsonPrimitive(true)) return null
        val rows = data["items"] as? JsonArray ?: return null
        val items = rows.filterIsInstance<JsonObject>().mapNotNull { it.wireString("text")?.takeIf(String::isNotBlank) }
        if (rows.isNotEmpty() && items.isEmpty()) return null
        return safeConfirmationText(if (items.isEmpty()) "我没记过这件事。" else
            "我记得的有：" + items.take(3).joinToString("") { "「${it.take(200).trimEnd('。')}」" } + "。")
    }

    private suspend fun invoke(name: String, args: JsonObject): JsonObject? =
        envelope(name, args)?.get("data") as? JsonObject

    private suspend fun envelope(name: String, args: JsonObject): JsonObject? {
        val subject = owner() ?: return null
        if (!enabled()) return null
        return try {
            val response = call(name, args)
            val root = response.structuredContent ?: parseObject(response.text)
            root?.takeIf { enabled() && owner() == subject && !response.isError && it["ok"] == JsonPrimitive(true) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
    }

    private fun bounded(text: String, limit: Int): String {
        val clean = safeConfirmationText(text)
        val count = clean.codePointCount(0, clean.length).coerceAtMost(limit)
        return clean.substring(0, clean.offsetByCodePoints(0, count))
    }

    private companion object {
        const val unavailable = "这会儿想不起来，等会儿再问我。"
        const val disabled = "你关了「让 SuperLine 记住聊过的事」，在「我的记忆」页底下能打开。"
    }
}
