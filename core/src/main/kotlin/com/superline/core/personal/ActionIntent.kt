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
    // Super-Line: "明早七点提醒我…" — a dated clock time followed by the reminder verb.
    private const val timedReminder = "(?:今天|今早|今晚|明天|明早|明晚|后天)[^，,；;。]{0,10}提醒"
    private val prefix = Regex("^(?:请您?|麻烦你?|帮我|给我|替我|再帮我)\\s*")
    private val reminder = Regex("($number)\\s*(分钟|个?小时)(?:以|之)?后\\s*提醒(?:我|一下我?)?\\s*(.*)")
    private val splitReminder = Regex("[，,；;。\\n、]|(?:并且|然后|同时|以及|还有|和|再|也)(?=(?:请|帮我)?$number\\s*(?:分钟|个?小时))")
    private val nextCommand = Regex("(?:[，,；;。、\\n]\\s*|然后|并且|同时|再帮我)(?:然后|并且|再|也)?(?=(?:请|帮我|给我|替我|麻烦你?)?(?:打开|记住|记一下|预约|约|逐条核对|核对|$number\\s*(?:分钟|个?小时)|$timedReminder))")
    private val question = Regex("怎么|如何|哪些|哪几个|有没有|是不是|是否|能不能|可不可以|为什么|[？?]|[吗呢么](?:[，,。！!\\s]|$)|核对到哪")
    fun isQuestion(raw: String, words: String = Recognition.fold(raw)) = question.containsMatchIn(words) || progressQuery(words)
    private val pastMemory = Regex("记过|(?<![不没])记得|记下(?:来)?[了没]|记住[了没]|(?:之前|上回|上次|先前).{0,10}让[你您]记")
    fun memoryQuestion(raw: String, words: String = Recognition.fold(raw)) = isQuestion(words) && pastMemory.containsMatchIn(words)
    private val negative = Regex("(?:记住|预约|核对|打开)(?:过|了)|先别|暂时别|别(?:再|帮我|给我)?(?:办|设|约|提醒|记住|打开|核对|试)|(?:不用|不要|无需|不必)(?:再|帮我|给我)?(?:办|设|约|提醒|记|打开|核对|试)|取消刚才|撤回|算了|算啦|不用了|不必了|举例|举个例|比如|例如|只是转述|如果|假如|假设|要是|只是问|先不要|(?:不要|别|不用)(?:再)?(?:操作|动|碰)|我自己(?:处理|来|弄|办|做|看)|想了解|想知道|或者|或是|还是|大约|大概|曾经|听说|据说|假定|讨论|怎么|如何|是不是|是否|[？?]|[吗么]$|[“”「」『』‘’\"']|(?:他|她|医生|有人|朋友|我)(?:刚才)?说")
    private val stopTask = Regex("(?:先)?(?:取消|停止|停下)(?:这项|这个|刚才的|那个|手机)?任务(?:吧)?")
    private val deniedOpen = Regex("(?:不要|不用|别)(?:再)?打开([^，,。；;！？?\\s]{1,40})")
    fun deniedApp(raw: String, words: String = Recognition.fold(raw)): String? = deniedOpen.find(words)?.groupValues?.get(1)
    private val memory = Regex("(?:记住|记一下|记下来)[，,：:\\s]*(.+)")
    private val phone = Regex("打开[^，,。；;]{1,60}(?:看|查).+")
    val trialId = Regex("(?:NCT[0-9]{8}|SLT-[0-9]+|ChiCTR[0-9]+)", RegexOption.IGNORE_CASE)
    private val retry = Regex("(?:上次(?:试验)?核对失败了?[，, ]*)?再试一(?:次|下)")
    private val trialCommand = Regex("(?:逐条)?核对(?:一下)?(?:.*(?:试验|这一项|那一项|这项|那项|条件|入组|标准).*|[.…]*|\\s*(?:NCT|SLT-|ChiCTR).*)", RegexOption.IGNORE_CASE)
    private val repeatCheck = Regex("""(?:再核对|重新核对|再核|(?:还是要)?重跑|再查一遍)(?:一次|一遍|一下)?\s*(?:(?:这(?:一)?项|这个|该|上次的|刚才的)(?:试验|核对)?|(?:NCT[0-9]{8}|ChiCTR[0-9]+|SLT-[0-9]+)(?:这个试验)?)?\s*(?:[，, ]*我同意)?""", RegexOption.IGNORE_CASE)
    private val explicitRerun = Regex("""(?:资料有更新[，, ]*请?|请)?(?:重新(?:发起(?:一次)?)?核对|(?:我)?还是要重跑|资料有更新[，, ]*请?再核对)(?:一次)?(?:这个试验|这项试验)?(?:[，, ]*我同意)?""")
    fun forceTrial(raw: String, words: String = Recognition.fold(raw)) = explicitRerun.matches(words) ||
        repeatCheck.matches(words) && (words.startsWith("重新核对") || words.startsWith("还是要重跑"))
    fun repeatTrial(raw: String, words: String = Recognition.fold(raw)) = retry.matches(words) || repeatCheck.matches(words) || forceTrial(words)
    private val ordinal = Regex("第($number)(?:项|个)")
    private val pointer = Regex("(?:第$number(?:项|个)|这(?:一)?[项个]|那(?:一)?[项个])")
    fun trialPointer(raw: String, words: String = Recognition.fold(raw)) = pointer.matches(command(words))
    private val pointedReview = Regex("(?:逐条)?核对(?:一下)?\\s*" + pointer.pattern)

    private val namedPointer = Regex("""(?:核对|[，,])\s*([A-Za-z0-9一-鿿 /-]+?)(?:那一?项|这一?项)$""")
    fun hasOrdinal(raw: String, words: String = Recognition.fold(raw)) = ordinal.containsMatchIn(words) || "上面那个" in words

    fun trialSelection(raw: String, choices: Map<String, String>, words: String = Recognition.fold(raw)): Map<String, String> {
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
    fun hasScheduleHint(raw: String, words: String = Recognition.fold(raw)) = scheduleHint.containsMatchIn(words)

    private val extraChat = Regex("[，,；;。]\\s*(?:另外|顺便|然后|也)?(?:再)?(?=聊聊|讲讲|解释一下|说说)")
    fun conversationPart(raw: String, words: String = Recognition.fold(raw)) = extraChat.find(words)?.let { words.substring(it.range.last + 1) }
    private val booking = Regex("(?:预约|约)(?:一下)?(?:[，,：:\\s]*(?:下|本|这|周|星期|礼拜|今|明|后|早|晚|午|抽|采|验|打针|注射|门诊|复诊|检查|[0-9一二三四五六七八九十]).*)?")
    private val bookingRequest = Regex("(?:请您?|麻烦你?|帮我|给我|替我|再帮我)(?:帮我)?(?:预约|约).*")
    private val clockWords = Regex("(上午|早上|早|下午|晚上|晚)?\\s*($number)\\s*(?:[:：]([0-5][0-9])|点(半|(?:$number)分)?)")

    // Super-Line: A short quoted name in a phone command ("新建联系人“随访测试”") is not quoted speech.
    private val shortQuote = Regex("[“「『‘\"]([^“”「」『』‘’\"]{1,16})[”」』’\"]")
    private fun unquotedNames(words: String) = if (!phoneOperation(words)) words else
        shortQuote.replace(words) { if (phoneVerb.containsMatchIn(it.groupValues[1])) it.value else "名" }

    // FX5: "set a reminder for X: <sentence that names the time>" quotes the sentence only for its time. A question mark
    // inside it is not a question to the assistant, and the sentence itself is not a command.
    private val timePhrase = Regex("^(?:请|麻烦你?)?按(?:下面这句话|这句话|这句|以下这句话|下面这句|上面这句话)里的?时间(?:给我|帮我|替我)?" +
        "(?:设|定|建)(?:置)?(?:一个|个|一条|条)?提醒[，,]?(?:内容是|提醒我)?(.{1,40}?)[：:](.+)$")
    private fun timePhraseReminder(id: String, words: String, today: LocalDate?): ActionIntent? {
        val m = timePhrase.matchEntire(clean(words)) ?: return null
        val what = m.groupValues[1].trim().trim('，', ',', '：', ':')
        val phrase = m.groupValues[2]
        val day = ScheduleBinding.date(phrase, today)
        if (what.isEmpty() || day == null) return ActionIntent(id, 0, "reminder_set", clarification = "哪天几点提醒你、提醒什么？")
        // A day without a clock time is reminded at nine in the morning; the receipt states the time.
        val time = explicitTime(phrase) ?: "09:00"
        return ActionIntent(id, 0, "reminder_set", buildJsonObject { put("at", "${day}T$time:00+08:00"); put("text", what) })
    }

    fun blocked(raw: String, original: String = Recognition.fold(raw)): Boolean {
        if (timePhrase.matches(clean(original))) return false
        // Super-Line: A direct instruction to forget or change a memory is a command, whatever negative words it carries.
        if (MemoryCommands.isCommand(original)) return false
        val words = unquotedNames(original)
        val body = webAddress.replace(words, "网页")
        if (explicitTask(words)) {
            // Search terms may themselves be a question. Only the imperative authorizes a handoff.
            // Super-Line: A question about what a page says is itself the lookup request.
            val request = if (browserTask(words) && Regex("查|看看|搜索").containsMatchIn(body))
                body.replace(Regex("哪些|有没有|[？?]|[吗呢么](?=[，,。！!？?\\s]|$)"), "")
            else if (webLookup(words)) body.replace(Regex("哪些|有没有|是什么|多少|哪一年|[？?]"), "") else body
            return isQuestion(request) || negative.containsMatchIn(request) || withdrawal(body)
        }
        return DailyCheckin.blockedReport(words) || DailyCheckin.recordQuestion(words) || isQuestion(words) ||
            !forceTrial(command(words)) && negative.containsMatchIn(words.trimEnd('。', '！', '!', ' '))
    }

    // Past-tense context and an emphatic "still" can precede a fresh request in the same turn.
    // Remove only these contextual words when deciding whether to consult the private classifier.
    private val pastContext = Regex("(?:记住|预约|核对|打开)(?:过|了)")
    private val renewedRequest = Regex("请|帮我|麻烦|重新|重跑|再办|再查|再核对|还是要")
    fun canClassifyCommand(raw: String, words: String = Recognition.fold(raw)): Boolean {
        if (!blocked(words)) return true
        if (DailyCheckin.blockedReport(words) || DailyCheckin.recordQuestion(words) || isQuestion(words) || !renewedRequest.containsMatchIn(words)) return false
        val remaining = pastContext.replace(words, "").replace("还是要", "要")
        return !negative.containsMatchIn(remaining)
    }

    fun withdrawal(raw: String, words: String = Recognition.fold(raw)) = Regex("先别办|先别设|先别约|先别记|算了|撤回|不用了|不要再办|取消刚才").containsMatchIn(words)

    private val webAddress = Regex("""https?://[A-Za-z0-9._~:/?#\[\]@!$&()*+,;=%-]+""", RegexOption.IGNORE_CASE)
    private val webTarget = "(?:这个|一下|网址|网站|网页|链接|页面|[：:\\s])*网页"
    private val browse = Regex("^(?:打开|访问|浏览|查看|看看|进入|点开|查询|查查|查|搜索)\\s*$webTarget" +
        "|^(?:去|到|在)\\s*$webTarget.*(?:查|看|浏览|搜索)" +
        // Super-Line: "上临江医院网站看看…" names the site and asks to look there.
        // A past visit ("上次在医院网站看到的…") is not a request to look again.
        "|^(?:去|到|在|上(?![次回周个月午]))\\s*[^，,。！!？?]{1,16}?(?:网站|官网|网页)\\s*(?:上|里)?\\s*(?:查(?![过了])|看(?![到过了])|浏览|搜索)" +
        "|^(?:用浏览器|在浏览器|上网|到网上|在网上|去网上).*(?:查|看|搜索|访问|打开|浏览)")
    private val device = Regex("^(?:(?:打开|启动|进入).{0,32}(?:应用|软件|手机|时钟|App)|(?:在|用|到)?手机(?:上|里|时钟|的).{0,32}(?:设|定|打开|启动|查|看|建))", RegexOption.IGNORE_CASE)
    fun browserTask(raw: String, words: String = Recognition.fold(raw)) = browse.containsMatchIn(webAddress.replace(command(words), "网页"))
    // Super-Line: A question about a page's content, or a request that demands the pages it was answered from, is a
    // browser job. It is never answered from memory or by guessing.
    private val webPlace = Regex("网页|网站|页面|网址|网上|官网")
    private val webAsk = Regex("查证|核实|核对|查一下|查查|查找|搜索|找到|找一下|告诉我|写的|写着|是什么|出处|来源|链接")
    fun webLookup(raw: String, words: String = Recognition.fold(raw)): Boolean {
        val body = webAddress.replace(words, " 网页 ")
        return (webAddress.containsMatchIn(words) || webPlace.containsMatchIn(body)) && webAsk.containsMatchIn(body)
    }
    fun explicitTask(raw: String, words: String = Recognition.fold(raw)) = browserTask(words) || webLookup(words) || device.containsMatchIn(command(words))

    // Super-Line: A command that names something on the phone and what to do with it goes to the phone task, which
    // tries it and reports what happened. Nothing is refused before it is tried.
    private val phoneObject = Regex("通讯录|联系人|电话本|文件夹|文件管理|(?:下载|文档|系统|手机)(?:目录|文件夹)|系统文件|相册|截图|截屏|屏幕亮度|亮度|音量|铃声|" +
        "静音|振动|震动|勿扰|蓝牙|WiFi|Wi-Fi|无线网|WLAN|移动数据|热点|飞行模式|手电筒|闹钟|计时器?|倒计时|秒表|日历|日程|备忘录|便签|录音|" +
        "相机|短信|壁纸|字体|定位|输入法|Download|Documents|DCIM|\\.(?:txt|pdf|jpe?g|png|docx?|xlsx?|mp[34])\\b", RegexOption.IGNORE_CASE)
    private val phoneVerb = Regex("保存|存(?:到|进|下|一下|上)|新建|添加|加(?:到|进|一个|个)|建(?:一个|个)|创建|删除|删掉|移动|移到|挪到|挪|复制|拷贝|" +
        "重命名|改名|设置|设为|设成|设到|设(?:个|一个)|调到|调成|调高|调低|调亮|调暗|调大|调小|打开|关闭|关掉|开启|开(?:个|一个|始)|启动|" +
        "拍(?:一张|张|个)|发(?:一条|条)|拨打|拨|录(?:一段|个)|截(?:个|一张)|清空|输入")
    private val statement = Regex("已经|刚才|刚刚|之前|昨天|上次|^我(?:把|将).{0,40}[了过][。！!]?$")
    fun phoneOperation(raw: String, words: String = Recognition.fold(raw)): Boolean {
        val cmd = command(words)
        return phoneObject.containsMatchIn(cmd) && phoneVerb.containsMatchIn(cmd) && !statement.containsMatchIn(clean(words)) &&
            (!medicalCommand.containsMatchIn(cmd) || "闹钟" in cmd)
    }
    /** A handoff whose goal is the patient's own words; it is dispatched without a model selection. */
    fun directTask(raw: String, words: String = Recognition.fold(raw)) = explicitTask(words) || phoneOperation(words)

    // Super-Line: A request to check his eligibility against a trial (named or shown with its conditions) reads the
    // prescreen with the conditions in the message, instead of asking which trial or searching memory.
    private val prescreenAsk = Regex("初筛|能不能参加|能否参加|可不可以参加|能参加|可以参加|符不符合|是否符合|是否(?:初步)?匹配|初步匹配|够不够条件|合不合适")
    private val prescreenObject = Regex("试验|项目|研究|条件|档案|资格")
    private val notMine = Regex("假设|假如|如果|要是|别人|病友|朋友|家人|群友|转述|不想|不要|不用|别(?:帮|替|给)|先别|只解释")
    fun prescreenRequest(raw: String, words: String = Recognition.fold(raw)) = prescreenAsk.containsMatchIn(words) && prescreenObject.containsMatchIn(words) &&
        !notMine.containsMatchIn(words)
    private val nativeCommand = Regex("^(?:请|帮我|麻烦|替我|给我)?(?:上网|搜索网页|查一下手机|查手机|查资料|操作手机|打开|整理文件|创建文件|生成文件|下载文件|读取文件|设置闹钟|设闹钟|定时执行|计算一下).+")
    private val webOrFile = Regex("^(?:请|帮我|替我|麻烦你)(?:查找|搜索|查|找|下载|整理|生成|导出|转换).*(?:网页|网站|开源|项目|文件|表格|文档|PDF|安卓版本).*$", RegexOption.IGNORE_CASE)
    private val medicalCommand = Regex("提醒|预约|核对试验|临床试验|记住|病程")
    fun progressQuery(raw: String, words: String = Recognition.fold(raw)) = clean(words).trimEnd('？', '?') in setOf("核对到哪了", "核对到哪里了", "核对进度", "核对到哪儿了")

    val otherWrites = setOf("checkin", "ledger_add", "ledger_correct", "scale_submit", "news_feedback", "revise_task")

    /** Existing record bindings still verify the date, measured value and source on dispatch. */
    fun otherToolAllowed(name: String, raw: String, words: String = Recognition.fold(raw)): Boolean = when (name) {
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

    fun parse(id: String, raw: String, today: LocalDate?, words: String = Recognition.fold(raw)): List<ActionIntent> {
        MemoryCommands.intent(id, words)?.let { return listOf(it) }
        timePhraseReminder(id, words, today)?.let { return listOf(it) }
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
    fun clarificationAnswer(id: String, raw: String, prior: ActionIntent, answer: String = Recognition.fold(raw),
        question: String? = null): ActionIntent? {
        if (blocked(answer)) return null
        val value = clean(answer)
        // FX6C: A yes to the assistant's confirmation of a booking confirms what that question said. Its date and service
        // are bound together with the original request, so a question that contradicts the request still asks again.
        if (prior.tool == "booking_propose" && ScheduleBinding.affirmative(value)) {
            val confirmed = question?.let(ScheduleBinding::confirmationBody) ?: return null
            return prior.copy(source = id, index = 0, words = prior.words + "，" + Recognition.fold(confirmed))
        }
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

    /**
     * FX6C: "就约早上第一个号" right after a booking request (whether its card was accepted or declined) continues that
     * request: same day and services, the first slot. [parsed] is what the message alone gave; it is kept unless it is
     * empty or a booking without its own date. A follow-up that names its own half-day replaces the earlier one.
     */
    fun continueBooking(id: String, raw: String, priorRequest: String?, today: LocalDate?, parsed: List<ActionIntent>,
        words: String = Recognition.fold(raw)): List<ActionIntent> {
        if (priorRequest == null || !ScheduleBinding.earliestFollowUp(words)) return parsed
        val ownBooking = parsed.singleOrNull()?.takeIf { it.tool == "booking_propose" }
        if (parsed.isNotEmpty() && !(ownBooking != null && ScheduleBinding.date(ownBooking.words, today) == null)) return parsed
        val prior = parse(id, priorRequest, today).singleOrNull()
            ?.takeIf { it.tool == "booking_propose" && it.clarification == null } ?: return parsed
        val base = if (ScheduleBinding.periodWord(words) != null) ScheduleBinding.withoutPeriod(prior.words) else prior.words
        // The opening "那就/好，" is not a constraint of the slot; only the choice itself joins the request.
        return listOf(prior.copy(source = id, index = 0, words = base + "，" + clean(ScheduleBinding.followChoice(words))))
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
        if (phoneOperation(actionWords)) return listOf(ActionIntent(id, 0, "delegate_task", field("goal", actionWords.trim())))
        if (prescreenRequest(actionWords) && !trialId.containsMatchIn(actionWords)) return emptyList()
        if (repeatTrial(cmd) || pointedReview.matches(cmd) || trialCommand.matches(cmd) ||
            cmd.startsWith("核对") && (ordinal.containsMatchIn(cmd) || "上面那个" in cmd || namedPointer.containsMatchIn(cmd))) {
            return listOf(ActionIntent(id, 0, "trial_match_start", words = cmd))
        }
        if (bookingRequest.matches(actionWords.trim()) || booking.matches(cmd) || Regex(".*(?:抽血|验血|采血|复诊|注射|打针).*[，, ]+(?:请)?出(?:预约)?方案").matches(cmd)) {
            return listOf(ActionIntent(id, 0, "booking_propose", words = cmd.replaceFirst(Regex("^(预约|约)一下"), "$1")))
        }
        val timed = Regex("^(.{2,24}?)(?:请|再|记得)?提醒我(?:一下)?(.+)$").matchEntire(cmd)
        if (timed != null && !cmd.startsWith("提醒我")) {
            val slot = slot(timed.groupValues[1], today)
            val body = timed.groupValues[2].trim()
            if (slot != null && body.isNotBlank() && body.length <= 80 && clockWords.find(body) == null) return listOf(ActionIntent(id, 0, "reminder_set",
                buildJsonObject { put("at", "${slot.first}T${slot.second}:00+08:00"); put("text", body) }))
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

    fun explicitTime(raw: String, words: String = Recognition.fold(raw)): String? {
        val m = clockWords.findAll(ScheduleBinding.withoutDates(words)).singleOrNull() ?: return null
        val (stated, hour, minutes, fraction) = m.destructured
        val period = stated.ifEmpty { if (Regex("[今明昨]晚").containsMatchIn(words)) "晚" else "" }
        val h = whole(hour) ?: return null
        val min = when { minutes.isNotEmpty() -> minutes.toInt(); fraction == "半" -> 30; fraction.isEmpty() -> 0
            else -> whole(fraction.removeSuffix("分")) ?: return null }
        val hh = if (period in setOf("下午", "晚上", "晚") && h in 1..11) h + 12 else h
        val time = runCatching { LocalTime.of(hh, min) }.getOrNull() ?: return null
        return time.format(DateTimeFormatter.ofPattern("HH:mm"))
    }
}
