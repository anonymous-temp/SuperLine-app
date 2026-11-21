package com.superline.core.personal

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.model.Part
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek
import kotlinx.serialization.json.*

/** Only patient words and authenticated read results can supply expected business arguments. */
internal data class ActionIntent(
    val source: String, val index: Int, val tool: String, val args: JsonObject = JsonObject(emptyMap()),
    val clarification: String? = null,
) {
    fun accepts(call: Part.ToolCall): Boolean {
        if (call.name != tool || clarification != null) return false
        val actual = parseObject(call.argsJson) ?: return false
        val business = if (tool == "delegate_task") actual - "title" else actual
        return business == args && (tool != "delegate_task" || actual.wireString("title") != null)
    }
}

internal object PatientActions {
    private const val number = "[0-9零〇一二两三四五六七八九十百千]+"
    private val prefix = Regex("^(?:请您?|麻烦你?|帮我|给我|替我|再帮我)\\s*")
    private val reminder = Regex("($number)\\s*(分钟|个?小时)(?:以|之)?后\\s*提醒(?:我|一下我?)?\\s*(.*)")
    private val splitReminder = Regex("[，,；;。\\n、]|(?:并且|然后|同时|以及|还有|和|再|也)(?=(?:请|帮我)?$number\\s*(?:分钟|个?小时))")
    private val nextCommand = Regex("(?:[，,；;。\\n、]\\s*|然后|并且|同时)(?:然后|并且|再|也)?(?=(?:请|帮我|给我)?(?:打开|记住.+|预约|约(?:周|明|今|下|抽血)|核对|$number\\s*(?:分钟|个?小时)))")
    private val negative = Regex("先别|暂时别|别(?:再|帮我|给我)?(?:办|设|约|提醒|记住|打开|核对|试)|(?:不用|不要|无需|不必)(?:再|帮我|给我)?(?:办|设|约|提醒|记|打开|核对|试)|取消刚才|撤回|算了|算啦|不用了|不必了|举例|举个例|比如|例如|只是转述|如果|假如|假设|要是|只是问|想了解|想知道|或者|或是|还是|大约|大概|曾经|听说|据说|假定|讨论|怎么|如何|是不是|是否|[？?]|[吗么]$|[“”「」『』‘’\"']|(?:他|她|医生|有人|朋友|我)(?:刚才)?说")
    private val memory = Regex("(?:记住|记一下|记下来)[，,：:\\s]*(.+)")
    private val phone = Regex("打开[^，,。；;]{1,60}(?:看|查).+")
    private val trialId = Regex("(?:NCT[0-9]{8}|SLT-[0-9]+|ChiCTR[0-9]+)", RegexOption.IGNORE_CASE)
    private val retry = Regex("(?:上次(?:试验)?核对失败了?[，, ]*)?再试一(?:次|下)")
    private val service = mapOf("抽血" to "lab", "验血" to "lab", "采血" to "lab", "打针" to "inject", "复诊" to "clinic")
    private val padRecord = Regex("(?:记住|记录|记一下|记下来|记)[，, ]*(今天|昨天|前天)?(?:我)?(?:用了?|换了?)($number)片(?:尿垫|垫子|垫)")
    private val extraChat = Regex("[，,；;。]\\s*(?:另外|顺便|然后|也)?(?:再)?(?=聊聊|讲讲|解释一下|说说)")
    fun conversationPart(words: String) = extraChat.find(words)?.let { words.substring(it.range.last + 1) }
    private val booking = Regex("(?:预约|约)(?:一下)?(.*)")
    private val dateWords = Regex("""\d{4}-\d\d-\d\d|今天|明天|后天|(?:下周|周|星期)[一二三四五六日天]""")
    private val clockWords = Regex("(上午|早上|早|下午|晚上|晚)?($number)(?:[:：]([0-5][0-9])|点(半|(?:$number)分)?)")

    fun blocked(words: String) = negative.containsMatchIn(words.trimEnd('。', '！', ' '))

    fun withdrawal(words: String) = Regex("先别办|先别设|先别约|先别记|算了|撤回|不用了|不要再办|取消刚才").containsMatchIn(words)

    private val nativeCommand = Regex("^(?:请|帮我|麻烦|替我|给我)?(?:上网|搜索网页|查一下手机|查手机|查资料|操作手机|打开|整理文件|创建文件|生成文件|下载文件|读取文件|设置闹钟|设闹钟|定时执行|计算一下).+")
    private val webOrFile = Regex("^(?:请|帮我|替我|麻烦你)(?:查找|搜索|查|找|下载|整理|生成|导出|转换).*(?:网页|网站|开源|项目|文件|表格|文档|PDF|安卓版本).*$", RegexOption.IGNORE_CASE)
    private val medicalCommand = Regex("提醒|预约|核对试验|临床试验|记住|病程")
    fun progressQuery(words: String) = clean(words).trimEnd('？', '?') in setOf("核对到哪了", "核对到哪里了", "核对进度", "核对到哪儿了")

    /** Existing record bindings still verify the date, measured value and source on dispatch. */
    fun otherToolAllowed(name: String, words: String): Boolean = when (name) {
        "checkin", "ledger_add" -> Regex("打卡|记(?:录|一下|账)|用了|起夜|片垫|PSA|睾酮|化验", RegexOption.IGNORE_CASE).containsMatchIn(words)
        "ledger_correct" -> Regex("更正|改正|纠正").containsMatchIn(words)
        "scale_submit" -> Regex("提交.{0,8}(?:量表|问卷)").containsMatchIn(words)
        "news_feedback" -> Regex("不感兴趣|少推|多推|不想看").containsMatchIn(words)
        "revise_task" -> Regex("补充|更改任务|修改任务|改一下任务").containsMatchIn(words)
        "cancel_task" -> Regex("取消任务|停止任务|停下任务").containsMatchIn(words)
        else -> false
    }

    private fun clean(words: String) = words.trim().trimEnd('。', '！', '!').trim()
    private fun command(words: String) = prefix.replaceFirst(prefix.replaceFirst(clean(words), ""), "").trim()
    private fun field(key: String, value: String) = buildJsonObject { put(key, value) }

    fun parse(id: String, words: String, today: LocalDate?): List<ActionIntent> {
        val actionWords = extraChat.find(words)?.let { words.take(it.range.first) } ?: words
        if (progressQuery(words)) return listOf(ActionIntent(id, 0, "trial_match_result"))
        if (blocked(words)) return emptyList()
        val segments = nextCommand.split(actionWords)
        val result = segments.map { parseCommand(id, it, today) }
        if (segments.size > 1 && result.any { it.isEmpty() })
            return listOf(ActionIntent(id, 0, "", clarification = "请把要我办理的几件事分开说。"))
        return result.flatten().mapIndexed { index, intent -> intent.copy(index = index) }
    }

    private fun parseCommand(id: String, actionWords: String, today: LocalDate?): List<ActionIntent> {
        val cmd = command(actionWords)
        val clauses = splitReminder.split(cmd).filter(String::isNotBlank)
        if (clauses.any { reminder.matches(command(it)) }) {
            if (!clauses.all { reminder.matches(command(it)) }) {
                return listOf(ActionIntent(id, 0, "reminder_set", clarification = "请分别说一下每条提醒的时间和事项。"))
            }
            return clauses.mapIndexed { i, clause ->
                val (amount, unit, target) = reminder.matchEntire(command(clause))!!.destructured
                val value = whole(amount)?.toLong()?.times(if (unit.endsWith("小时")) 60 else 1)
                val reason = when {
                    value == null || value !in 1L..1440L -> "请告诉我 1 到 1440 分钟之间的提醒时间。"
                    target.isBlank() || target.length > 80 -> "您想让我提醒什么事？"
                    else -> null
                }
                ActionIntent(id, i, "reminder_set", buildJsonObject {
                    if (value != null) put("in_minutes", value); put("text", target.trim())
                }, reason)
            }
        }
        padRecord.matchEntire(cmd)?.let { match ->
            val count = whole(match.groupValues[2])
            val args = buildJsonObject { if (count != null) put("pads", count) }
            val bound = bindPatientRecord("checkin", args, PatientWriteTurn(id, actionWords, today))
            return listOf(ActionIntent(id, 0, "checkin", if (bound == null) args else JsonObject(bound - "source_text"),
                clarification = if (bound == null) "请告诉我是哪一天、用了几片垫子。" else null))
        }
        if (cmd in setOf("记住", "记一下", "记下来")) return listOf(ActionIntent(id, 0, "remember",
            clarification = "您想让我记住哪一项？"))
        val preference = memory.matchEntire(cmd)?.groupValues?.get(1)
            ?: Regex("(.+?)[，, ]+(?:记住|记一下)").matchEntire(cmd)?.groupValues?.get(1)
        if (preference != null && preference.length > 190) return listOf(ActionIntent(id, 0, "remember",
            clarification = "请单独说一下最想记住的那一项。"))
        if (preference != null) return listOf(ActionIntent(id, 0, "remember", field("text", preference.trim())))
        if ((phone.matches(cmd) || nativeCommand.matches(clean(actionWords)) || webOrFile.matches(clean(actionWords))) &&
            (!medicalCommand.containsMatchIn(cmd) || "闹钟" in cmd)) return listOf(ActionIntent(id, 0, "delegate_task", field("goal", clean(actionWords))))
        if (retry.matches(cmd) || cmd.startsWith("核对") && trialId.findAll(cmd).count() == 1) {
            return listOf(ActionIntent(id, 0, "trial_match_start",
                trialId.find(cmd)?.let { field("trial_id", it.value) } ?: JsonObject(emptyMap())))
        }
        if (booking.matches(cmd)) {
            val remainder = clockWords.replace(dateWords.replace(cmd.removePrefix("预约").removePrefix("约"), ""), "")
            val type = service.filterKeys { it in cmd }.values.distinct().singleOrNull()
            val slot = slot(cmd, today)
            if (type == null || slot == null || remainder.trim() !in service) return listOf(ActionIntent(id, 0, "booking_propose", clarification =
                if (type == null) "您要预约哪项检查或复诊？" else "您想约哪一天、几点？"))
            val item = buildJsonObject { put("service", type); put("date", slot.first.toString()); put("time", slot.second) }
            return listOf(ActionIntent(id, 0, "booking_propose", buildJsonObject { put("items", JsonArray(listOf(item))) }))
        }
        if (cmd.startsWith("提醒") || "后提醒" in cmd) {
            val target = cmd.removePrefix("提醒我").trim()
            val slot = slot(target, today)
            val body = clockWords.find(target)?.let { target.substring(it.range.last + 1).trim() }.orEmpty()
            if (slot != null && body.isNotBlank() && body.length <= 80) return listOf(ActionIntent(id, 0, "reminder_set",
                buildJsonObject { put("at", "${slot.first}T${slot.second}:00+08:00"); put("text", body) }))
            return listOf(ActionIntent(id, 0, "reminder_set", clarification = "您想哪天几点提醒，提醒什么事？"))
        }
        return emptyList()
    }

    private fun whole(s: String): Int? {
        if (s.length > 8 || !Regex("(?:[0-9]+|[零〇一二两三四五六七八九十百千]+)").matches(s)) return null
        // Reject malformed unit order and ambiguous abbreviated hundreds.
        if (s.any { it in "百千十" } && !Regex("(?:[一二两三四五六七八九]千)?(?:零?[一二两三四五六七八九]百)?(?:零?[一二两三四五六七八九]?十)?(?:零?[一二两三四五六七八九])?").matches(s)) return null
        if (Regex("[百千][一二两三四五六七八九]$").containsMatchIn(s)) return null
        return parseQuantity(s)?.toInt()
    }

    private fun slot(words: String, today: LocalDate?): Pair<LocalDate, String>? {
        val day = dateWords.findAll(words).singleOrNull()?.value ?: return null
        val date = when (day) {
            "今天" -> today
            "明天" -> today?.plusDays(1)
            "后天" -> today?.plusDays(2)
            else -> if (day.first().isDigit()) runCatching { LocalDate.parse(day) }.getOrNull() else today?.let {
                val weekday = DayOfWeek.of("一二三四五六日天".indexOf(day.last()).coerceAtMost(6) + 1)
                if (day.startsWith("下周")) it.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1).plusDays(weekday.value - 1L)
                else it.with(TemporalAdjusters.nextOrSame(weekday))
            }
        } ?: return null
        val m = clockWords.findAll(words).singleOrNull() ?: return null
        val (period, hour, minutes, fraction) = m.destructured
        val h = whole(hour) ?: return null
        val min = when { minutes.isNotEmpty() -> minutes.toInt(); fraction == "半" -> 30; fraction.isEmpty() -> 0
            else -> whole(fraction.removeSuffix("分")) ?: return null }
        val hh = if (period in setOf("下午", "晚上", "晚") && h in 1..11) h + 12 else h
        val time = runCatching { LocalTime.of(hh, min) }.getOrNull() ?: return null
        return date to time.format(DateTimeFormatter.ofPattern("HH:mm"))
    }
}
