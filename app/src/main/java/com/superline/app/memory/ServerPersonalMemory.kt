package com.superline.app.memory

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.mcp.wireString
import com.superline.core.personal.ActionReplyPolicy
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
        if (content.isBlank()) return MemoryWrite(MemoryStage.Clarify, "要记的内容不能为空。")
        val source = memorySource(users) ?: return MemoryWrite(MemoryStage.Clarify, "请明确告诉我要记住哪一项。")
        val quote = safeConfirmationText(source.text)
        if (quote.codePointCount(0, quote.length) > 200) return MemoryWrite(MemoryStage.Clarify, "要记的这句话太长。请单独说一下最想记住的那一项。")
        val actual = preference(quote)
        val requested = preference(content)
        if (!related(actual, requested)) return MemoryWrite(MemoryStage.Clarify, "待记内容与您说的那件事无关。请确认要记住的是哪一项。")
        if (negation.containsMatchIn(actual) != negation.containsMatchIn(requested)) {
            return MemoryWrite(MemoryStage.Clarify, "待记内容把您说的要做和不要做弄反了，意思相反。请确认要记住的内容。")
        }
        if (conflictingSchedule(actual, requested)) {
            return MemoryWrite(MemoryStage.Clarify, "待记的时段或号次与您说的安排相反。请确认要记住的时间。")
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
            return MemoryWrite(MemoryStage.Unknown, "暂时无法确认这条偏好是否已保存。")
        if (result.isError || envelope["ok"] != JsonPrimitive(true)) return MemoryWrite(MemoryStage.Unavailable, unavailable)
        if (data == null) return MemoryWrite(MemoryStage.Unknown, "暂时无法确认这条偏好是否已保存。")
        return when (data.wireString("status")) {
            "saving" -> MemoryWrite(MemoryStage.Saving, "正在保存您的偏好。")
            "remembered" -> {
                val ref = data.wireString("line_id")?.takeIf { it.startsWith("mem:") && it.length > 4 }
                    ?: return MemoryWrite(MemoryStage.Unknown, "暂时无法确认这条偏好是否已保存。")
                when {
                    data["pending"] == JsonPrimitive(true) || "pending" in ref ->
                        MemoryWrite(MemoryStage.PendingSync, "已接收您的偏好，正在等待同步。", ref)
                    data["readable"] == JsonPrimitive(true) || requestId != null && owner() == identity &&
                        confirmedReadable(ref, content) ->
                        MemoryWrite(MemoryStage.Readable, "已记住，可以在“我的记忆”里查看。", ref)
                    else -> MemoryWrite(MemoryStage.Accepted, "已记住您的偏好。", ref)
                }
            }
            "not_remembered" -> MemoryWrite(MemoryStage.NotRemembered, "这条属于病程记录，本次没有存为偏好。")
            else -> MemoryWrite(MemoryStage.Unknown, "暂时无法确认这条偏好是否已保存。")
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
        if (term.isBlank()) return "请给出要回想的内容。"
        val receipt = envelope("mem_recall", buildJsonObject {
            put("query", term)
            put("limit", 8)
        }) ?: return unavailable
        return ActionReplyPolicy.memoryRecallAnswer(receipt) ?: unavailable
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
        const val unavailable = "现在取不到长期记忆，请稍后再试。"
        const val disabled = "长期记忆已关闭，可在记忆与技能里开启。"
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
