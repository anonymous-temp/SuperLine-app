package com.superline.core.personal

import com.superline.core.mcp.wireString
import java.time.LocalDate
import kotlinx.serialization.json.*

/** Recognize complete first-person observations. A partially understood report needs clarification. */
internal object DailyCheckin {
    private const val day = "(?:今天|今日|今早|今晨|今晚|昨天|昨日|前天)"
    private const val count = "([零〇一二两三四五六七八九十0-9]+)"
    private const val pad = "(?:尿垫|护垫|垫片|垫子|垫|尿裤)"
    private const val exercise = "(?:盆底肌?(?:训练|练习)?|凯格尔(?:训练)?|提肛(?:练习)?)"
    private val instruction = Regex("^(?:请|帮我|麻烦)?(?:记一下|记下来|记下|记住|记录|记入|记到|记上|记)(?:[，,：:\\s]*)")
    // Super-Line: "把今天两组盆底训练记下" frames the report inside the instruction.
    private val framed = Regex("^把(.+?)都?(?:记下来?|记上|记一下|记录下来|(?:记到|记进|记入)[^，,。；;]{0,12})$")
    private val checkinLabel = Regex("^(?:$day(?:的)?)?(?:日常)?打卡(?:记录)?[，,：:\\s]*")
    private val reportPrefix = Regex("^(?:我|$day|的|一共|总共|共|这次|感觉|有过|出现了?)*")
    private val questionMarker = Regex("几(?:片|组|回|次)|多少|记过没有|记没记|记了没|打过卡没")
    private val observationTopic = Regex("打(?:过|了)?卡|尿垫|护垫|垫片|用垫|起夜|夜尿|盆底|凯格尔|提肛|小便|漏尿")
    private val pieces = Regex("[，,。；;、：:\\n]+|并且|然后|以及|(?:还|和)(?=(?:用|换|起|练|做|夜里|夜间|起夜|盆底))")
    private val lookup = Regex("^(?:请|帮我|麻烦)?(?:查一下|查查|查一查|查看|看看|查询)")
    private val fields = mapOf(
        "pads" to Regex("(?:(?:用|换)(?:了|过)?$count(?:片|块|张)$pad|(?:用垫|换垫|$pad)(?:用|换)?了?$count(?:片|块|张)|没(?:有)?(?:用|换)$pad)"),
        "nocturia" to Regex("(?:(?:夜里|夜间|晚上|昨晚|昨夜)(?:起来?|上厕所|小便|排尿)了?$count(?:回|趟|次)|(?:起夜|夜尿)了?$count(?:回|趟|次)|(?:夜里|夜间|晚上|昨晚|昨夜)上了?$count(?:次|趟)厕所|起了?$count(?:回|趟|次)夜|没(?:有)?起夜)"),
        "pfmt_sets" to Regex("(?:$exercise(?:练|做|完成)?了?$count(?:组)|(?:练|做|完成)?了?$count(?:组)(?:的)?$exercise|没(?:有)?练$exercise)"),
    )
    private val symptom = Regex("(?:小便|排尿|尿道|下腹|会阴|伤口)(?:时|的时候)?(?:有点|有些|有|很|比较)?(?:疼痛?|痛|刺痛|灼热|不适|不舒服)|(?:有点|有些|有)?(?:尿急|尿频|漏尿|血尿|尿痛|排尿困难)")
    private val prohibited = Regex("要是|假定|打算|计划|预计|想要|明天|后天|听说|转述|别人|家人|我(?:爸|妈|父亲|母亲|爱人|朋友)|(?:护士|大夫|病友|同事|邻居).{0,4}(?:说|提到)|先别记|别记")
    val points = mapOf("pads" to "x_pads", "nocturia" to "x_nocturia", "pfmt_sets" to "x_pfmt_sets", "symptoms" to "x_symptom")
    fun excluded(raw: String, words: String = Recognition.fold(raw)) = prohibited.containsMatchIn(words)

    fun blockedReport(raw: String, words: String = Recognition.fold(raw)) = excluded(words) && (observationTopic.containsMatchIn(words) || "片垫" in words)

    fun recordQuestion(raw: String, words: String = Recognition.fold(raw)): Boolean {
        if (!PatientActions.isQuestion(words) && !questionMarker.containsMatchIn(words) && !lookup.containsMatchIn(words)) return false
        if (Regex("偏好|喜好|喜欢|记忆|爱听|为什么|怎么办|正常吗|严重吗").containsMatchIn(words)) return false
        val asksForRecord = Regex("打(?:过|了)?卡|记(?:了|过|下|录|没)|查查").containsMatchIn(words)
        return asksForRecord && (observationTopic.containsMatchIn(words) || fields.values.any { it.containsMatchIn(words) } ||
            Regex("^(?:我)?(?:今天|今日|昨天)(?:我)?(?:已经?|有没有)?记(?:过|了|没)(?:了|吗|么|没有|没|呢|[？?。 ])*$").matches(words))
    }

    fun clauses(text: String): List<String> = pieces.split(text).map { raw ->
        val body = instruction.replaceFirst(raw.trim(), "")
        checkinLabel.replaceFirst(body, "").trim()
    }.filter(String::isNotBlank)

    fun intent(id: String, cmd: String, words: String, today: LocalDate?): ActionIntent? {
        if (excluded(cmd)) return null
        val parts = clauses(framed.matchEntire(cmd)?.groupValues?.get(1) ?: cmd)
        val values = mutableMapOf<String, JsonPrimitive>()
        var incomplete = false
        var recognized = false
        val symptoms = mutableListOf<String>()
        for (part in parts) {
            val value = reportPrefix.replaceFirst(part, "")
            val description = value.removePrefix("症状是").removePrefix("症状为")
            if (description != value && description.isNotBlank() && description.length <= 80) {
                symptoms += description
                continue
            }
            if (value.isEmpty()) continue
            val field = fields.entries.firstNotNullOfOrNull { (key, pattern) ->
                pattern.matchEntire(value)?.let { key to it }
            }
            if (field != null) {
                recognized = true
                val countText = field.second.groupValues.drop(1).firstOrNull(String::isNotEmpty)
                val quantity = if (countText == null) 0 else runCatching { parseQuantity(countText)?.intValueExact() }.getOrNull()
                val limit = when (field.first) { "pads" -> 10; "nocturia" -> 8; else -> 6 }
                if (quantity == null || quantity !in 0..limit || values.put(field.first, JsonPrimitive(quantity)) != null) incomplete = true
            } else if (symptom.matches(value)) {
                symptoms += value
            } else incomplete = true
        }
        if (symptoms.isNotEmpty()) values["symptoms"] = JsonPrimitive(symptoms.joinToString("，"))
        if (!recognized && values.isEmpty() && !checkinLabel.containsMatchIn(instruction.replaceFirst(cmd, ""))) return null
        val bound = if (incomplete) null else bindPatientRecord("checkin", JsonObject(values), PatientWriteTurn(id, words, today))
        return ActionIntent(id, 0, "checkin", JsonObject(bound?.minus("source_text").orEmpty()), words = cmd,
            clarification = if (bound == null) "哪天、什么情况？比如用了几片垫、起夜几次、哪里不舒服。" else null)
    }

    fun receipt(intent: ActionIntent, data: JsonObject): ActionReceipt {
        val day = data.wireString("observed_at") ?: return ActionReceipt("unknown")
        if (runCatching { LocalDate.parse(day) }.isFailure || intent.args.wireString("observed_at")?.let { it != day } == true)
            return ActionReceipt("unknown")
        val requested = points.keys.intersect(intent.args.keys)
        if (requested.isEmpty()) return ActionReceipt("unknown")
        if (data.wireString("status") == "already_recorded") {
            val rows = (data["existing_items"] as? JsonArray).orEmpty() + listOfNotNull(data["existing"] as? JsonObject)
            val details = rows.filterIsInstance<JsonObject>().distinctBy { it["point"] }.mapNotNull {
                val key = points.entries.find { entry -> it.wireString("point") == entry.value }?.key
                val value = (it["value"] as? JsonPrimitive)?.contentOrNull
                if ((it["id"] as? JsonPrimitive)?.longOrNull == null || key == null || value == null) null else description(key, value)
            }
            return if (details.isEmpty()) ActionReceipt("unknown")
                else ActionReceipt("existing_checkin", at = day, detail = details.joinToString("、"))
        }
        val ids = data["recorded"] as? JsonArray ?: return ActionReceipt("unknown")
        if (ids.size != requested.size || ids.distinct().size != ids.size ||
            ids.any { it !is JsonPrimitive || it.isString || (it.longOrNull ?: 0) <= 0 }) return ActionReceipt("unknown")
        return ActionReceipt("daily_recorded", ref = ids.first().jsonPrimitive.content, at = day,
            detail = requested.joinToString("、") { description(it, intent.args.getValue(it).jsonPrimitive.content) })
    }

    fun readAnswer(date: LocalDate, data: JsonObject?): String {
        val facts = data?.get("facts") as? JsonArray ?: return "这天的打卡记录现在查不到。"
        val records = facts.filterIsInstance<JsonObject>().mapNotNull { row ->
            if (row.wireString("observed_at")?.take(10) != date.toString()) return@mapNotNull null
            val key = points.entries.find { it.value == row.wireString("point") }?.key ?: return@mapNotNull null
            val value = (row["value"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            description(key, value)
        }
        return when {
            records.isNotEmpty() -> "$date 记过的有：${records.joinToString("、")}。"
            facts.size >= 50 || data["truncated"] == JsonPrimitive(true) -> "说不准这天打过卡没有。"
            else -> "$date 没有打卡记录。"
        }
    }

    private fun description(key: String, value: String) = when (key) {
        "pads" -> "用垫${value}片"
        "nocturia" -> "起夜${value}次"
        "pfmt_sets" -> "盆底练习${value}组"
        else -> value
    }
}
