package com.superline.core.personal

import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.model.Part
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.*

/** A single authorized command. Contextual arguments are bound only after model selection. */
internal data class ActionIntent(
    val source: String, val index: Int, val tool: String, val args: JsonObject = JsonObject(emptyMap()),
    val clarification: String? = null,
    val words: String = "",
    val force: Boolean = false,
    val classified: Boolean = false,
    val trialCandidates: Map<String, String> = emptyMap(),
) {
    fun accepts(call: Part.ToolCall): Boolean {
        if (call.name != tool || clarification != null) return false
        val actual = parseObject(call.argsJson) ?: return false
        val business = if (tool == "delegate_task") actual - "title" else actual
        if (tool == "booking_propose") {
            val items = actual["items"] as? JsonArray ?: return false
            if (!PatientActions.hasScheduleHint(words) || actual.keys != setOf("items") || items.size !in 1..6) return false
            return items.all { element ->
                val item = element as? JsonObject ?: return@all false
                val date = item.wireString("date") ?: return@all false
                val time = item.wireString("time") ?: return@all false
                item.keys.all { it in setOf("service", "date", "time", "dept") } &&
                    item.wireString("service") in setOf("lab", "clinic", "inject") &&
                    runCatching { LocalDate.parse(date) }.isSuccess &&
                    Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]").matches(time) &&
                    !(Regex("上午|早晨|早上|早[0-9一二三四五六七八九十]").containsMatchIn(words) && time >= "12:00")
            }
        }
        if (tool == "trial_match_start") {
            val id = actual.wireString("trial_id")
            return actual.keys == setOf("trial_id") && id != null && id in trialCandidates
        }
        return business == args && (tool != "delegate_task" || actual.wireString("title") != null)
    }
}

internal object PatientActions {
    private const val number = "[0-9零〇一二两三四五六七八九十百千]+"
    private val prefix = Regex("^(?:请您?|麻烦你?|帮我|给我|替我|再帮我)\\s*")
    private val reminder = Regex("($number)\\s*(分钟|个?小时)(?:以|之)?后\\s*提醒(?:我|一下我?)?\\s*(.*)")
    private val splitReminder = Regex("[，,；;。\\n、]|(?:并且|然后|同时|以及|还有|和|再|也)(?=(?:请|帮我)?$number\\s*(?:分钟|个?小时))")
    private val nextCommand = Regex("(?:[，,；;。、\\n]\\s*|然后|并且|同时|再帮我)(?:然后|并且|再|也)?(?=(?:请|帮我|给我|替我|麻烦你?)?(?:打开|记住|记一下|预约|约|逐条核对|核对|$number\\s*(?:分钟|个?小时)))")
    private val question = Regex("怎么|如何|哪些|哪几个|有没有|是不是|是否|能不能|可不可以|为什么|[？?]|[吗呢么](?:[，,。！!\\s]|$)|核对到哪")
    fun isQuestion(words: String) = question.containsMatchIn(words) || progressQuery(words)
    private val pastMemory = Regex("记过|记得|记下(?:来)?[了没]|记住[了没]|(?:之前|上回|上次|先前).{0,10}让[你您]记")
    fun memoryQuestion(words: String) = isQuestion(words) && pastMemory.containsMatchIn(words)
    private val negative = Regex("(?:记住|预约|核对|打开)(?:过|了)|先别|暂时别|别(?:再|帮我|给我)?(?:办|设|约|提醒|记住|打开|核对|试)|(?:不用|不要|无需|不必)(?:再|帮我|给我)?(?:办|设|约|提醒|记|打开|核对|试)|取消刚才|撤回|算了|算啦|不用了|不必了|举例|举个例|比如|例如|只是转述|如果|假如|假设|要是|只是问|想了解|想知道|或者|或是|还是|大约|大概|曾经|听说|据说|假定|讨论|怎么|如何|是不是|是否|[？?]|[吗么]$|[“”「」『』‘’\"']|(?:他|她|医生|有人|朋友|我)(?:刚才)?说")
    private val stopTask = Regex("(?:先)?(?:取消|停止|停下)(?:这项|这个|刚才的|那个|手机)?任务(?:吧)?")
    private val deniedOpen = Regex("(?:不要|不用|别)(?:再)?打开([^，,。；;！？?\\s]{1,40})")
    fun deniedApp(words: String): String? = deniedOpen.find(words)?.groupValues?.get(1)
    private val memory = Regex("(?:记住|记一下|记下来)[，,：:\\s]*(.+)")
    private val phone = Regex("打开[^，,。；;]{1,60}(?:看|查).+")
    val trialId = Regex("(?:NCT[0-9]{8}|SLT-[0-9]+|ChiCTR[0-9]+)", RegexOption.IGNORE_CASE)
    private val retry = Regex("(?:上次(?:试验)?核对失败了?[，, ]*)?再试一(?:次|下)")
    private val trialCommand = Regex("(?:逐条)?核对(?:一下)?(?:.*(?:试验|这一项|那一项|这项|那项|条件|入组|标准).*|[.…]*|\\s*(?:NCT|SLT-|ChiCTR).*)", RegexOption.IGNORE_CASE)
    private val repeatCheck = Regex("""(?:再核对|重新核对|再核|(?:还是要)?重跑|再查一遍)(?:一次|一遍|一下)?\s*(?:(?:这(?:一)?项|这个|该|上次的|刚才的)(?:试验|核对)?|(?:NCT[0-9]{8}|ChiCTR[0-9]+|SLT-[0-9]+)(?:这个试验)?)?\s*(?:[，, ]*我同意)?""", RegexOption.IGNORE_CASE)
    private val explicitRerun = Regex("""(?:资料有更新[，, ]*请?|请)?(?:重新(?:发起(?:一次)?)?核对|(?:我)?还是要重跑|资料有更新[，, ]*请?再核对)(?:一次)?(?:这个试验|这项试验)?(?:[，, ]*我同意)?""")
    fun forceTrial(words: String) = explicitRerun.matches(words) ||
        repeatCheck.matches(words) && (words.startsWith("重新核对") || words.startsWith("还是要重跑"))
    fun repeatTrial(words: String) = retry.matches(words) || repeatCheck.matches(words) || forceTrial(words)
    private val ordinal = Regex("第($number)(?:项|个)")
    private val pointer = Regex("(?:第$number(?:项|个)|这(?:一)?[项个]|那(?:一)?[项个])")
    fun trialPointer(words: String) = pointer.matches(command(words))
    private val pointedReview = Regex("(?:逐条)?核对(?:一下)?\\s*" + pointer.pattern)

    private val namedPointer = Regex("""(?:核对|[，,])\s*([A-Za-z0-9一-鿿 /-]+?)(?:那一?项|这一?项)$""")
    fun hasOrdinal(words: String) = ordinal.containsMatchIn(words) || "上面那个" in words

    fun trialSelection(words: String, choices: Map<String, String>): Map<String, String> {
        val indexes = ordinal.findAll(words).map { whole(it.groupValues[1]) }.toList()
        val index = if ("上面那个" in words) 1 else indexes.singleOrNull()
        val byIndex = if (index != null || indexes.isNotEmpty()) {
            choices.keys.elementAtOrNull((index ?: 0) - 1)?.let(::setOf).orEmpty()
        } else choices.keys
        val titleWords = namedPointer.find(words)?.groupValues?.get(1)?.trim()?.takeUnless { it in setOf("逐条", "一下") }
        val tokens = Regex("[A-Za-z][A-Za-z0-9/-]+").findAll(words).map { it.value }.filterNot { trialId.matches(it) }.toList()
        val byName = choices.filter { (_, title) ->
            (titleWords == null || title.contains(titleWords, ignoreCase = true)) &&
                tokens.all { title.contains(it, ignoreCase = true) }
        }
        val fullTitles = choices.filterValues { it.isNotBlank() && words.contains(it, ignoreCase = true) }
        return byName.filterKeys { it in byIndex && (fullTitles.isEmpty() || it in fullTitles) }
    }

    private val preamble = Regex("^(?:好的?|行|可以|再试一(?:次|下))[，,、\\s]+")
    private val scheduleHint = Regex("[0-9〇零一二两三四五六七八九十]+\\s*(?:[:：月日号点时])|周|星期|礼拜|今天|明天|后天|今早|明早|明晚|月底|月初|下个|开诊日|工作日|早|上午|下午|中午|晚上|上次的时间|那个时段|这个时段")
    fun hasScheduleHint(words: String) = scheduleHint.containsMatchIn(words)

    private val extraChat = Regex("[，,；;。]\\s*(?:另外|顺便|然后|也)?(?:再)?(?=聊聊|讲讲|解释一下|说说)")
    fun conversationPart(words: String) = extraChat.find(words)?.let { words.substring(it.range.last + 1) }
    private val booking = Regex("(?:预约|约)(?:一下)?(?:[，,：:\\s]*(?:下|本|这|周|星期|礼拜|今|明|后|早|晚|午|抽|采|验|打针|注射|门诊|复诊|检查|[0-9一二三四五六七八九十]).*)?")
    private val bookingRequest = Regex("(?:请您?|麻烦你?|帮我|给我|替我|再帮我)(?:帮我)?(?:预约|约).*")
    private val clockWords = Regex("(上午|早上|早|下午|晚上|晚)?\\s*($number)\\s*(?:[:：]([0-5][0-9])|点(半|(?:$number)分)?)")

    fun blocked(words: String): Boolean {
        // Super-Line: A direct instruction to forget or change a memory is a command, whatever negative words it carries.
        if (MemoryCommands.isCommand(words)) return false
        val body = webAddress.replace(words, "网页")
        if (explicitTask(words)) {
            // Search terms may themselves be a question. Only the imperative authorizes a handoff.
            val request = if (browserTask(words) && Regex("查|看看|搜索").containsMatchIn(body))
                body.replace(Regex("哪些|有没有|[？?]$"), "") else body
            return isQuestion(request) || negative.containsMatchIn(request) || withdrawal(body)
        }
        return DailyCheckin.blockedReport(words) || DailyCheckin.recordQuestion(words) || isQuestion(words) ||
            !forceTrial(command(words)) && negative.containsMatchIn(words.trimEnd('。', '！', ' '))
    }

    // Past-tense context and an emphatic "still" can precede a fresh request in the same turn.
    // Remove only these contextual words when deciding whether to consult the private classifier.
    private val pastContext = Regex("(?:记住|预约|核对|打开)(?:过|了)")
    private val renewedRequest = Regex("请|帮我|麻烦|重新|重跑|再办|再查|再核对|还是要")
    fun canClassifyCommand(words: String): Boolean {
        if (!blocked(words)) return true
        if (DailyCheckin.blockedReport(words) || DailyCheckin.recordQuestion(words) || isQuestion(words) || !renewedRequest.containsMatchIn(words)) return false
        val remaining = pastContext.replace(words, "").replace("还是要", "要")
        return !negative.containsMatchIn(remaining)
    }

    fun withdrawal(words: String) = Regex("先别办|先别设|先别约|先别记|算了|撤回|不用了|不要再办|取消刚才").containsMatchIn(words)

    private val webAddress = Regex("""https?://[A-Za-z0-9._~:/?#\[\]@!$&()*+,;=%-]+""", RegexOption.IGNORE_CASE)
    private val webTarget = "(?:这个|一下|网址|网站|网页|链接|页面|[：:\\s])*网页"
    private val browse = Regex("^(?:打开|访问|浏览|查看|看看|进入|点开|查询|查查|查|搜索)\\s*$webTarget" +
        "|^(?:去|到|在)\\s*$webTarget.*(?:查|看|浏览|搜索)" +
        "|^(?:用浏览器|在浏览器|上网|到网上|在网上|去网上).*(?:查|看|搜索|访问|打开|浏览)")
    private val device = Regex("^(?:(?:打开|启动|进入).{0,32}(?:应用|软件|手机|时钟|App)|(?:在|用|到)?手机(?:上|里|时钟|的).{0,32}(?:设|定|打开|启动|查|看|建))", RegexOption.IGNORE_CASE)
    fun browserTask(words: String) = browse.containsMatchIn(webAddress.replace(command(words), "网页"))
    fun explicitTask(words: String) = browserTask(words) || device.containsMatchIn(command(words))
    private val nativeCommand = Regex("^(?:请|帮我|麻烦|替我|给我)?(?:上网|搜索网页|查一下手机|查手机|查资料|操作手机|打开|整理文件|创建文件|生成文件|下载文件|读取文件|设置闹钟|设闹钟|定时执行|计算一下).+")
    private val webOrFile = Regex("^(?:请|帮我|替我|麻烦你)(?:查找|搜索|查|找|下载|整理|生成|导出|转换).*(?:网页|网站|开源|项目|文件|表格|文档|PDF|安卓版本).*$", RegexOption.IGNORE_CASE)
    private val medicalCommand = Regex("提醒|预约|核对试验|临床试验|记住|病程")
    fun progressQuery(words: String) = clean(words).trimEnd('？', '?') in setOf("核对到哪了", "核对到哪里了", "核对进度", "核对到哪儿了")

    val otherWrites = setOf("checkin", "ledger_add", "ledger_correct", "scale_submit", "news_feedback", "revise_task")

    /** Existing record bindings still verify the date, measured value and source on dispatch. */
    fun otherToolAllowed(name: String, words: String): Boolean = when (name) {
        "checkin", "ledger_add" -> !DailyCheckin.excluded(words) && Regex("^(?:今天|昨天|本次)?(?:打卡|记录|记一下|记账|记入病程)").containsMatchIn(command(words))
        "ledger_correct" -> Regex("^(?:更正|改正|纠正)").containsMatchIn(command(words))
        "scale_submit" -> Regex("^提交.{0,8}(?:量表|问卷)").containsMatchIn(command(words))
        "news_feedback" -> Regex("不感兴趣|少推|多推|不想看").containsMatchIn(words)
        "revise_task" -> Regex("^(?:补充|更改任务|修改任务|改一下任务)").containsMatchIn(command(words))
        else -> false
    }

    private fun clean(words: String) = words.trim().trimEnd('。', '！', '!').trim()
    private fun command(words: String) = prefix.replaceFirst(prefix.replaceFirst(clean(words), ""), "").trim()
    private fun field(key: String, value: String) = buildJsonObject { put(key, value) }

    fun parse(id: String, words: String, today: LocalDate?): List<ActionIntent> {
        MemoryCommands.intent(id, words)?.let { return listOf(it) }
        val actionWords = extraChat.find(words)?.let { words.take(it.range.first) } ?: words
        if (blocked(words)) return emptyList()
        // Acknowledgements and retry qualifiers introduce the following command.
        val body = preamble.replaceFirst(actionWords.trim(), "")
        val segments = nextCommand.split(body)
        if (segments.size == 1) return parseCommand(id, body, today)
        val parsed = segments.map { parseCommand(id, it, today) }
        val actions = if (parsed.all { it.isNotEmpty() }) parsed.flatten()
            else parseCommand(id, body, today)
        return actions.mapIndexed { index, intent -> intent.copy(index = index) }
    }

    /** Only a short answer to the immediately preceding clarification inherits its command. */
    fun clarificationAnswer(id: String, answer: String, prior: ActionIntent): ActionIntent? {
        if (blocked(answer)) return null
        val value = clean(answer)
        val fits = when (prior.tool) {
            "booking_propose", "sched_constraints" -> ScheduleBinding.earliestChoice(value) || hasScheduleHint(value) && Regex(
                "(?:(?:就|选|定在|改到|下个|下|本|这|周|星期|礼拜|工作日|开诊日|今|明|后|天|早晨|早上|上午|中午|下午|晚上|早|晚|" +
                    "抽血|验血|采血|打针|复诊|门诊|注射|的|半|点|时|分|年|月|日|号|$number)|[-/:：，,\\s])+"
            ).matches(value)
            "trial_match_start" -> trialId.matches(value) || value == "上面那个" || namedPointer.matches("核对$value") || Regex("(?:第$number|这|那)(?:个|项|个试验|项试验)").matches(value)
            else -> false
        }
        return if (fits) prior.copy(source = id, index = 0, words = prior.words + "，" + value) else null
    }

    private fun parseCommand(id: String, actionWords: String, today: LocalDate?): List<ActionIntent> {
        val cmd = command(actionWords)
        if (stopTask.matches(cmd)) return listOf(ActionIntent(id, 0, "cancel_task", words = cmd))
        if (explicitTask(actionWords)) return listOf(ActionIntent(id, 0, "delegate_task", field("goal", actionWords.trim())))
        val clauses = splitReminder.split(cmd).filter(String::isNotBlank)
        if (clauses.any { reminder.matches(command(it)) }) {
            if (!clauses.all { reminder.matches(command(it)) }) {
                return listOf(ActionIntent(id, 0, "reminder_set", clarification = "几个提醒请一条一条说：什么时候、什么事。"))
            }
            return clauses.mapIndexed { i, clause ->
                val (amount, unit, target) = reminder.matchEntire(command(clause))!!.destructured
                val value = whole(amount)?.toLong()?.times(if (unit.endsWith("小时")) 60 else 1)
                val reason = when {
                    value == null || value !in 1L..1440L -> "提醒时间要在 1 分钟到 24 小时以内。"
                    target.isBlank() || target.length > 80 -> "提醒你什么事？"
                    else -> null
                }
                ActionIntent(id, i, "reminder_set", buildJsonObject {
                    if (value != null) put("in_minutes", value); put("text", target.trim())
                }, reason)
            }
        }
        DailyCheckin.intent(id, cmd, actionWords, today)?.let { return listOf(it) }
        if (cmd in setOf("记住", "记一下", "记下来")) return listOf(ActionIntent(id, 0, "remember",
            clarification = "你想让我记哪件事？"))
        val preference = memory.matchEntire(cmd)?.groupValues?.get(1)
            ?: Regex("(.+?)[，, ]+(?:记住|记一下)").matchEntire(cmd)?.groupValues?.get(1)
        if (preference != null && preference.length > 190) return listOf(ActionIntent(id, 0, "remember",
            clarification = "一次说一件要记的事就行。"))
        if (preference != null) return listOf(ActionIntent(id, 0, "remember", field("text", preference.trim())))
        if ((phone.matches(cmd) || nativeCommand.matches(clean(actionWords)) || webOrFile.matches(clean(actionWords))) &&
            (!medicalCommand.containsMatchIn(cmd) || "闹钟" in cmd)) return listOf(ActionIntent(id, 0, "delegate_task", field("goal", clean(actionWords))))
        if (repeatTrial(cmd) || pointedReview.matches(cmd) || trialCommand.matches(cmd) ||
            cmd.startsWith("核对") && (ordinal.containsMatchIn(cmd) || "上面那个" in cmd || namedPointer.containsMatchIn(cmd))) {
            return listOf(ActionIntent(id, 0, "trial_match_start", words = cmd))
        }
        if (bookingRequest.matches(actionWords.trim()) || booking.matches(cmd) || Regex(".*(?:抽血|验血|采血|复诊|注射|打针).*[，, ]+(?:请)?出(?:预约)?方案").matches(cmd)) {
            return listOf(ActionIntent(id, 0, "booking_propose", words = cmd.replaceFirst(Regex("^(预约|约)一下"), "$1")))
        }
        if (cmd.startsWith("提醒我") || cmd == "提醒") {
            val target = cmd.removePrefix("提醒我").trim()
            val slot = slot(target, today)
            val body = clockWords.find(target)?.let { target.substring(it.range.last + 1).trim() }.orEmpty()
            if (slot != null && body.isNotBlank() && body.length <= 80) return listOf(ActionIntent(id, 0, "reminder_set",
                buildJsonObject { put("at", "${slot.first}T${slot.second}:00+08:00"); put("text", body) }))
            return listOf(ActionIntent(id, 0, "reminder_set", clarification = "哪天几点提醒你、提醒什么？"))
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
        val date = ScheduleBinding.date(words, today) ?: return null
        return date to (explicitTime(words) ?: return null)
    }

    fun explicitTime(words: String): String? {
        val m = clockWords.findAll(ScheduleBinding.withoutDates(words)).singleOrNull() ?: return null
        val (period, hour, minutes, fraction) = m.destructured
        val h = whole(hour) ?: return null
        val min = when { minutes.isNotEmpty() -> minutes.toInt(); fraction == "半" -> 30; fraction.isEmpty() -> 0
            else -> whole(fraction.removeSuffix("分")) ?: return null }
        val hh = if (period in setOf("下午", "晚上", "晚") && h in 1..11) h + 12 else h
        val time = runCatching { LocalTime.of(hh, min) }.getOrNull() ?: return null
        return time.format(DateTimeFormatter.ofPattern("HH:mm"))
    }
}
