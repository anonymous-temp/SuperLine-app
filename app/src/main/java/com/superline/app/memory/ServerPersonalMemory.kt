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
import java.text.Normalizer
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

    override suspend fun write(text: String, users: List<PersonalMessage>, requestId: String?): MemoryWrite {
        if (!enabled()) return MemoryWrite(MemoryStage.Disabled, disabled)
        val identity = owner() ?: return MemoryWrite(MemoryStage.Unavailable, unavailable)
        val content = bounded(text.trim(), 200)
        if (content.isBlank()) return MemoryWrite(MemoryStage.Clarify, "没听出要记什么。")
        val source = memorySource(users) ?: return MemoryWrite(MemoryStage.Clarify, "你想让我记哪件事？")
        val quote = safeConfirmationText(source.text)
        if (quote.codePointCount(0, quote.length) > 200) return MemoryWrite(MemoryStage.Clarify, "太长了，一次说一件要记的事就行。")
        val actual = preference(quote)
        val requested = preference(content)
        if (!related(actual, requested)) return MemoryWrite(MemoryStage.Clarify, "这和你刚才说的对不上，你想让我记哪件事？")
        if (negation.containsMatchIn(actual) != negation.containsMatchIn(requested)) {
            return MemoryWrite(MemoryStage.Clarify, "这和你说的意思反了，你是要还是不要？")
        }
        if (conflictingSchedule(actual, requested)) {
            return MemoryWrite(MemoryStage.Clarify, "时间和你说的反了，你想要哪个时间？")
        }
        val legacyId = UUID.nameUUIDFromBytes("$identity\n${source.id}\n$content".toByteArray())
        if (!enabled() || owner() != identity) return MemoryWrite(MemoryStage.Unavailable, unavailable)
        val arguments = buildJsonObject {
            put("text", content)
            put("source_text", quote)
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

    private fun memorySource(messages: List<PersonalMessage>): PersonalMessage? {
        val users = messages.filter { it.role == "user" && it.taskId == null && !it.error }.takeLast(2)
        val latest = users.lastOrNull() ?: return null
        val previous = users.getOrNull(0)?.takeUnless { it.id == latest.id }
        if (negativeRequest.containsMatchIn(latest.text)) return null
        val acknowledged = acknowledgement.containsMatchIn(latest.text)
        val candidate = when {
            (acknowledged || explicitRequest.containsMatchIn(latest.text)) && preference(latest.text).isNotBlank() -> latest
            acknowledged || explicitRequest.containsMatchIn(latest.text) -> previous
            else -> previous?.takeIf { explicitRequest.containsMatchIn(it.text) || acknowledgement.containsMatchIn(it.text) }
        }
        return candidate?.takeUnless {
            negativeRequest.containsMatchIn(it.text) || preference(it.text).isBlank()
        }
    }

    private fun preference(words: String): String {
        var text = Normalizer.normalize(words, Normalizer.Form.NFKC).lowercase().trim()
        text = acknowledgement.replaceFirst(text, "")
        text = filler.replace(explicitRequest.replace(text, ""), "")
        for ((pattern, replacement) in synonyms) text = pattern.replace(text, replacement)
        return text.trim { !it.isLetterOrDigit() }
    }

    private fun related(actual: String, requested: String): Boolean {
        if (actual == requested) return actual.isNotBlank()
        val mentioned = procedure.findAll(actual).map { it.value }.toSet()
        if (mentioned.isNotEmpty() && procedure.findAll(requested).any { it.value !in mentioned }) return false
        fun subject(text: String) = scheduleWords.replace(negation.replace(text, " "), " ")
        val sourceSubject = subject(actual)
        val requestedSubject = subject(requested)
        if (sourceSubject.none(Char::isLetterOrDigit) && requestedSubject.none(Char::isLetterOrDigit) &&
            scheduleChoices.any { it.containsMatchIn(actual) && it.containsMatchIn(requested) }) return true

        fun anchors(text: String): Set<String> {
            return words.findAll(text).flatMap { match ->
                val word = match.value
                if (word.length > 2 && match.groups[1] != null) word.windowed(2).asSequence() else sequenceOf(word)
            }.toSet()
        }
        // Shared scheduling words alone do not link two different procedures.
        val source = anchors(sourceSubject.takeIf { it.any(Char::isLetterOrDigit) } ?: actual)
        return anchors(requestedSubject.takeIf { it.any(Char::isLetterOrDigit) } ?: requested).any(source::contains)
    }

    private fun conflictingSchedule(actual: String, requested: String): Boolean {
        return scheduleChoices.any { choices ->
            fun scopes(text: String) = clauseBreak.split(text).flatMap { clause ->
                choices.findAll(clause).map { match ->
                    val choice = match.value.takeUnless { it.startsWith("第") } ?: "其他号次"
                    choice to negation.containsMatchIn(clause.take(match.range.first))
                }
            }.toSet()
            val source = scopes(actual)
            val draft = scopes(requested)
            val sourceChoices = source.map { it.first }.toSet()
            val draftChoices = draft.map { it.first }.toSet()
            source.any { (choice, negative) -> (choice to !negative) in draft && (choice to negative) !in draft } ||
                sourceChoices.isNotEmpty() && draftChoices.isNotEmpty() && sourceChoices.intersect(draftChoices).isEmpty()
        }
    }

    private companion object {
        const val unavailable = "这会儿想不起来，等会儿再问我。"
        const val disabled = "你关了「让小茵记住聊过的事」，在「我的记忆」页底下能打开。"
        val explicitRequest = Regex("帮我记(?:住|一下|下来)?|记住|记一下|记下来|别忘|\\bremember\\b", RegexOption.IGNORE_CASE)
        val negativeRequest = Regex("(?:不要|别|不用|无需)\\s*(?:再|帮我)?记|\\b(don't|do not) remember\\b", RegexOption.IGNORE_CASE)
        val acknowledgement = Regex("""^(?:对的?|是的|没错)(?:[\p{P}\s]+|$)""")
        val filler = Regex("""以后|今后|往后|一律|每次|都(?=约|预约|安排|要|选|用|去|在|喝|吃)|^请|^的|^(?:我|了)(?=[\p{P}\s]*$)""")
        val synonyms = listOf(
            Regex("采血|验血") to "抽血",
            Regex("注射") to "打针",
            Regex("看复诊|回诊") to "复诊",
            Regex("早晨|清早|上午|清晨|一早") to "早上",
            Regex("午后") to "下午",
            Regex("傍晚|夜间") to "晚上",
            Regex("第(?:一|1)个?(?:预约)?(?:号|时段)|首个?(?:号|时段)|最早的?(?:号|时段)") to "首号",
            Regex("最后一个?(?:号|时段)|最晚的?(?:号|时段)") to "末号",
        )
        val negation = Regex("""不(?!锈钢|过|错|妨)|别(?!的|人)|避免|拒绝|没有|没|\b(?:no|not|never|don't)\b""")
        val clauseBreak = Regex("""[，,。；;！？!?、\n\r]+""")
        val scheduleChoices = listOf(
            Regex("早上|下午|晚上"),
            Regex("""首号|末号|第[二三四五六七八九十\d]+个?(?:号|时段)"""),
        )
        val procedure = Regex("抽血|打针|复诊|尿检|核磁|超声|(?<![a-z])ct(?![a-z])")
        val scheduleWords = Regex("""预约|挂号|约|安排|喜欢|偏好|选|早上|下午|晚上|首号|末号|\b(?:prefer|like|book|schedule|first|last|morning|afternoon|evening)\b|(?:我|在|的)""")
        val words = Regex("""(\p{IsHan}+)|[a-z0-9]+""")
    }
}
