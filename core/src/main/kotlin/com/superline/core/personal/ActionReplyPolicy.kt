package com.superline.core.personal

import com.superline.core.mcp.ConfirmFeedback
import com.superline.core.mcp.ConfirmKind
import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.superline.core.cards.CardMarkers
import com.wangzan101.mika.core.model.Part
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** The journal contains source keys, business identifiers and evidence, never model prose or credentials. */
@Serializable
data class ActionReceipt(val stage: String, val ref: String? = null, val at: String? = null, val value: Int? = null,
    val detail: String? = null, val availableTimes: List<String> = emptyList(), val today: String? = null)

@Serializable
data class PersonalOperation(
    val owner: String, val source: String, val index: Int, val tool: String,
    val fingerprint: String, val requestId: String, val callId: String,
    val receipt: ActionReceipt = ActionReceipt("dispatching"), val taskId: String? = null,
)

object ActionReplyPolicy {
    const val busy = "正在办…"
    private val nativeCardClaims = listOf("放在确认卡上", "放到确认卡", "在卡上确认", "确认卡已弹", "已弹出确认卡",
        "已生成确认卡", "已开始核对", "开始核对", "正在核对", "约好了", "已提交预约", "预约成功", "时段已锁定")
    private val readPromises = listOf("我现在去查", "现在就去查", "现在帮您查", "马上帮您查", "马上帮你查",
        "马上去查", "这就查", "这就去查", "这就帮您查", "这就帮你查", "我现在就查", "我现在查一下")
    private val claims = listOf("提醒好了", "我在后台办", "设好了", "设好啦", "已经设", "已设", "设好提醒", "会提醒", "后提醒您", "后提醒你", "后叫您",
        "记住了", "已记住", "记下了", "已记下", "记好了", "已保存", "正在保存", "约好了", "已经约", "已预约",
        "预约好了", "预约成功", "已提交预约", "已经提交", "时段已锁定", "在卡上确认", "卡上换时间", "确认卡已弹",
        "这就打开", "我来打开", "我这就去", "我去打开", "已经打开", "已打开", "正在打开", "我再去试", "我再试",
        "又试过", "核对已", "正在核对", "已交给手机任务", "已设好", "我来提醒", "我会提醒", "我马上去办",
        "提醒已经", "已经设定", "这次还是没成功", "正在为您预约", "已入账", "已经记入", "已记入",
        "已经替您约", "已为您设", "已经帮您设", "帮您设好了", "已帮您约", "这就去试", "马上帮您打开",
        "已排上", "正在帮您预约", "正在帮您设置", "已经办好", "我现在去办", "已安排", "已经安排", "已提交", "已为您", "已经帮您", "已经为您", "已为你",
        "已经开始核对", "正在逐条核对", "已启动核对", "已创建", "已写入", "已登记", "正在写入",
        "已在办理", "正在办理", "要重跑", "已重新提交", "已经在核对", "好了告诉您", "好了告诉你",
        "先停下", "已停下", "已停止", "已取消", "停下了", "停止了", "取消了",
        "已经保存", "已经记下", "已添加", "已设置", "正在提交", "已经交给手机", "任务已受理",
        // Forgetting and changing a memory are writes too: only the memory service's receipt can say they happened.
        "忘掉了", "已忘掉", "忘记了", "已忘记", "已经忘", "删掉了", "已删掉", "已删除", "已经删", "改好了", "已改好", "已改成",
        "已更新", "更新好了", "已修改", "已经改", "不会再提到", "不会再透露", "不再提到", "不再透露") + nativeCardClaims + readPromises
    private val claimWords = Regex(claims.joinToString("|") { Regex.escape(it) })
    private val cardWords = Regex(nativeCardClaims.joinToString("|") { Regex.escape(it) })
    private const val obsoleteFallback = "这轮没有可核实的办理结果"
    private const val noReadRecord = "记录里没查到这件事。"
    private val obsoleteSentence = Regex(Regex.escape(obsoleteFallback) + "[。，、\\s]*")
    private fun withoutObsoleteFallback(text: String) = if (obsoleteFallback in text) obsoleteSentence.replace(text, "").trim() else text
    private val prefixes = (claims + obsoleteFallback + noReadRecord).flatMap { word -> (1 until word.length).map(word::take) }
        .distinct().sortedByDescending(String::length)
    private val quotes = Regex("""“[^”]*”|「[^」]*」|‘[^’]*’|"[^"]*" """.trimEnd())
    private val clauses = Regex("[，,。！？!?；;\\n]")
    private fun claim(text: String, pattern: Regex = claimWords): Boolean = clauses.split(quotes.replace(text, "")).any { clause ->
        pattern.findAll(clause).any { match ->
            val before = clause.take(match.range.first).trim()
            val after = clause.drop(match.range.last + 1).trim()
            !(after.startsWith("吗") || after.startsWith("呢") ||
                clause.endsWith("吗") && (before.endsWith("需要") || before.endsWith("希望") || before.endsWith("想让")) ||
                (match.value in setOf("已为您", "已经帮您", "已经为您", "已为你") &&
                    (after.startsWith("查到") || after.startsWith("找到"))) || before.startsWith("如果") || before.startsWith("假如") || before.endsWith("没有") ||
                before.endsWith("并未") || before.endsWith("未") || before.endsWith("没") || before.endsWith("还没") ||
                before.endsWith("是否") || before.endsWith("要不要") || before.endsWith("可以") || before.endsWith("才能") ||
                before.endsWith("不能说") || before.endsWith("例如") || before.endsWith("比如"))
        }
    }

    // Free-form drafts do not carry write evidence. Detect commitments by their object and
    // predicate as well as fixed phrases. Confirmed action sentences bypass this path.
    private val actionObject = Regex("试验|核对|预约|约号|时段|抽血|提醒|偏好|记忆|手机任务|美团|药店|订单|任务")
    private val commitment = Regex("交由|交给|着手|排入|排进|办妥|搞定|落实|处理中|办理中|安排中|启动了|" +
        "(?:已(?:经)?|正在|开始|马上|这就|我会|我来|我将|我负责|我帮您|我帮你)" +
        "(?:再|先|重新|逐条|帮您|为您|替您|给您|帮你|为你|替你|给你|把这项|把这个|办理这项)*" +
        "(?:办|安排|处理|跑|核对|提交|预约|约|设|保存|记入|登记|打开|取消)")
    private fun unsupported(text: String): Boolean = claim(text) ||
        actionObject.containsMatchIn(quotes.replace(text, "")) && claim(text, commitment)

    internal fun safeTitle(title: String) = title.takeUnless(::unsupported).orEmpty()

    /** Stock task chat has no native card surface for these medical operations. */
    fun stockCardText(text: String, medicalRequest: Boolean): String {
        val medical = medicalRequest || medicalCardRequest(text)
        val unsupported = if (medical) claim(text) else "卡" in text && claim(text, cardWords)
        return if (unsupported) "约检查、核对试验，请回到和小茵的聊天里说。" else text
    }

    private val medicalContext = Regex("临床试验|试验|入组|入选|抽血|采血|验血|复诊|注射|打针|医院|就诊")
    fun medicalCardRequest(text: String): Boolean = !PatientActions.explicitTask(text) && medicalContext.containsMatchIn(text) &&
        Regex("预约|约.{0,10}(?:血|针|门诊|复诊)|核对|入组|入选|确认卡").containsMatchIn(text)

    private val stopDraft = Regex("停下|取消|停止|暂停|先不.{1,12}了")
    internal fun phoneAdvice(draft: String, active: Int): String {
        val instructions = withoutObsoleteFallback(draft).split(Regex("(?<=[。！？!?\\n])")).map(String::trim)
            .filter { it.isNotEmpty() && !stopDraft.containsMatchIn(it) && !unsupported(it) }
        val status = when (active) {
            0 -> ""
            1 -> "刚才让手机办的事还在办，要停吗？"
            else -> "手机上还有几件事在办。要停哪件，就在那件的卡片上点停止。"
        }
        return (listOf(status) + instructions).filter(String::isNotBlank).joinToString("\n")
            .ifEmpty { "这次没让手机去办新的事。" }
    }

    private fun asksAboutMemory(question: String) = PatientActions.memoryQuestion(question) || "记忆" in question

    /** FX6C: A booking day cannot be bound without the server date; say so instead of confirming a guessed date. */
    internal fun dateUnavailable(day: String?) =
        "现在取不到今天的日期，" + (day?.let { "${it}是几号我说不准，" } ?: "") + "先不约，免得约错日子。过一会儿再跟我说一次。"

    // FX6C: Saying that something was looked up ("排期查询没返回结果", "我查了一下", "系统显示…") is a claim about a
    // read. In a turn that called no tool at all, it is not true and is not published.
    private val lookupClaims = listOf("查询没返回", "没返回结果", "没有返回结果", "没返回", "未返回", "返回结果", "返回的结果",
        "查询结果", "查询失败", "查询超时", "排期查询", "排期显示", "排期上", "排期里", "排班显示", "系统显示", "系统里显示",
        "系统上显示", "系统那边", "系统里没", "系统没", "我查了", "我查过", "查了一下", "查过了", "帮你查了", "帮你查过",
        "给你查了", "替你查了", "帮您查了", "刚查了", "刚查过", "刚才查了", "刚才查过", "已经查", "已查", "查到了", "查到的",
        "没查到", "查不到结果", "显示约满", "显示已满", "号都满了", "号已经满", "都约满了")
    private val lookupWords = Regex(lookupClaims.joinToString("|") { Regex.escape(it) })
    private fun lookupClaim(text: String) = claim(text, lookupWords)
    // An opening "我查了一下（你的记录），" only frames what follows, which may come from the records already given to the
    // model. Without a lookup that framing clause is dropped; a claimed result of a lookup still is not published.
    private val lookupFraming = Regex("(?:^|(?<=[。！？!?\\n]))\\s*(?:我这边|我|刚才?|刚刚)?(?:已经)?(?:帮你|给你|替你|帮您)?" +
        "(?:查了一下|查了查|查了|查过了|查过|查到了)[^，,。！？!?\\n]{0,12}[，,：:]\\s*")
    internal const val NO_LOOKUP = "这次我没去查，也没办成。再说一次要办的事就行。"
    internal const val NO_LOOKUP_ANSWER = "这次我没去查，说不准。想查的话跟我说一声。"

    /**
     * FX6C: A successful record write in this turn is said in the server's own words ([says], the receipts' `say`).
     * The model's own "记下了" is not published without evidence, so the receipt takes the place of the no-record
     * fallback, or follows whatever else was said (the emergency advice, an answer).
     */
    internal fun withRecorded(text: String, says: List<String>): String {
        val told = says.map(String::trim).filter(String::isNotEmpty).distinct()
            .filterNot { say -> text.replace(" ", "").contains(say.replace(" ", "").trimEnd('。')) }
        if (told.isEmpty()) return text
        val kept = text.lines().filterNot { it.trim() in setOf(NO_RECORD, NO_LOOKUP, NO_LOOKUP_ANSWER, noReadRecord) }
            .joinToString("\n").trim()
        return (listOf(kept) + told).filter(String::isNotEmpty).joinToString("\n")
    }
    private const val NO_RECORD = "我这边查不到记录，说不准办成没有。"

    internal class Publication(private val hasLiveTask: () -> Boolean = { false }, private val request: String = "",
        private val lookedUp: () -> Boolean = { true }) {
        private fun unverified(text: String) = unsupported(text) ||
            hasLiveTask() && claim(text, stopDraft) ||
            actionObject.containsMatchIn(request) && claim(text, commitment) ||
            !lookedUp() && lookupClaim(text)
        private var held = false
        fun preview(text: String): String {
            if (held || obsoleteFallback in text || noReadRecord in text) return busy
            if (unverified(text)) {
                held = true
                return busy
            }
            // Hold only a suffix that could become a claim in the next SSE fragment.
            val suffix = prefixes.firstOrNull { text.endsWith(it) }
            // The first 好 is also a complete, harmless acknowledgement in ordinary chat.
            return if (suffix == null) text else text.dropLast(suffix.length) + (if (suffix.startsWith("好")) "好" else "")
        }
        fun progress(status: String) = if (held) busy else status
        /** Only the sentences without an unverified claim. A reply to a danger sign keeps its advice sentence by sentence. */
        fun verifiedSentences(draft: String): String = withoutObsoleteFallback(draft).replace(noReadRecord, "")
            .split(Regex("(?<=[。！？!?\\n])")).filter { it.isNotBlank() && !unverified(it.trim()) }.joinToString("").trim()
        fun finish(draft: String, question: String? = null, readAnswer: String? = null): String {
            if (noReadRecord in draft && readAnswer == null) return noReadRecord
            val text = withoutObsoleteFallback(draft).replace(noReadRecord, "").trim()
                .let { if (lookedUp()) it else lookupFraming.replace(it, "").trim() }
            if (text.isNotEmpty() && !unverified(text)) return text
            if (question == null && readAnswer == null && draft.isBlank()) return draft
            if (!readAnswer.isNullOrBlank()) return readAnswer
            // FX6C: The draft reported a lookup that never happened. Say that nothing was looked up.
            if (!lookedUp() && lookupClaim(draft)) return if (question == null) NO_LOOKUP else NO_LOOKUP_ANSWER
            if (question == null) return NO_RECORD
            // Only an independent memory answer can survive removal of an unsupported write claim.
            // Other clauses may depend on it (for example, instructions to attend a nonexistent booking).
            if (asksAboutMemory(question) || "喜欢" in question) {
                val preference = Regex("(?:^|[，,。！!；;\\n])\\s*((?:您|你)(?:喜欢|爱听|平时喜欢)[^，,。！？!?；;\\n]+)")
                    .findAll(text).map { it.groupValues[1] }.firstOrNull { !unverified(it) }
                if (preference != null) return "$preference。"
            }
            return if (asksAboutMemory(question)) "我说不准之前记上没有。" else noReadRecord
        }
    }

    /** A read can establish an existing preference or run, never a new write in this turn. */
    internal fun readAnswer(question: String, tool: String, result: Part.ToolResult, recallRequested: Boolean = false): String? {
        if (result.isError) return null
        val envelope = parseObject(result.content) ?: return null
        // The managed recall_history adapter returns server recall text in this field.
        // Local transcript search uses "history", which cannot attest to a saved preference.
        if (tool == "recall_history" && (recallRequested || asksAboutMemory(question) || "喜欢" in question)) {
            return envelope.wireString("memory")?.takeIf(String::isNotBlank)?.take(1500)
        }
        if (envelope["ok"] != JsonPrimitive(true)) return null
        val payload = envelope["data"] ?: return null
        val data = payload as? JsonObject
        if (tool == "trial_prescreen" && data != null) {
            val trials = trialChoices(data)
            if (trials.isNotEmpty()) {
                val names = trials.entries.joinToString("、") { (id, title) -> if (title.isBlank()) id else "$title（$id）" }
                return "初步筛到这几个试验：$names。能不能参加，要研究医生定。"
            }
            if (data["trials"] == JsonArray(emptyList())) return "这次没筛到合适的试验。"
        }
        if (tool == "mem_recall" && (recallRequested || asksAboutMemory(question) || "喜欢" in question)) {
            return memoryRecallAnswer(envelope)
        }
        if (tool == "trial_match_result" && "核对" in question) {
            if (data == null || !data.completeTrialRuns()) return null
            val rows = (data["runs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val id = rows.map { it.wireString("trial_id") }.distinct().singleOrNull() ?: return null
            val asked = PatientActions.trialId.findAll(question).map { it.value }.toSet()
            if (asked.isNotEmpty() && asked != setOf(id)) return null
            val latest = rows.first()
            if (latest["historical"] == JsonPrimitive(true)) return null
            val stage = trial(latest, id)
            if (stage.stage.startsWith("trial_")) return sentence(ActionIntent("", 0, tool), stage)
        }
        val summary = envelope.wireString("say")?.takeIf { it.isNotBlank() && noReadRecord !in it && !unsupported(it) }
        return when {
            summary != null -> summary
            CardMarkers.fromTool(envelope).isNotEmpty() -> "结果在下面的卡片里。"
            payload != JsonNull && (data == null || data.keys.any { it != "truncated" }) -> "查到了，但看不出更多细节。"
            else -> null
        }
    }

    /** Both the managed memory adapter and the directly offered read use the same receipt. */
    fun memoryRecallAnswer(envelope: JsonObject): String? {
        if (envelope["ok"] != JsonPrimitive(true)) return null
        val data = envelope["data"] as? JsonObject ?: return null
        if (data["truncated"] == JsonPrimitive(true)) return null
        val rows = data["items"] as? JsonArray ?: return null
        val items = rows.filterIsInstance<JsonObject>().mapNotNull { it.wireString("text")?.takeIf(String::isNotBlank) }
        if (rows.isNotEmpty() && items.isEmpty()) return null
        val answer = if (items.isEmpty()) "我没记过这件事。" else
            "我记得的有：" + items.take(3).joinToString("") { "「${it.take(200).trimEnd('。')}」" } + "。"
        // Super-Line: Where the answer was read from is internal; the patient only hears what is remembered.
        return com.superline.core.mcp.safeConfirmationText(answer)
    }

    private val timeOfDay = Regex("(?:[01]?[0-9]|2[0-3]):[0-5][0-9]")
    private val offeredSlot = Regex("""(?<![0-9:])(?:(\d{4}-\d{2}-\d{2})\s+)?((?:[01]?\d|2[0-3]):[0-5]\d)(?![0-9:])""")
    private fun bookingRefusal(intent: ActionIntent, error: JsonObject?, data: JsonObject, envelope: JsonObject, serverTime: String?): ActionReceipt {
        val fields = listOfNotNull(error, error?.get("details") as? JsonObject, data)
        val message = error?.wireString("message").orEmpty()
        val reason = fields.firstNotNullOfOrNull { it.wireString("closed_reason") }
            ?: message.substringBefore("最近可约时段")
        val requested = (intent.args["items"] as? JsonArray)?.singleOrNull() as? JsonObject
        val date = requested?.wireString("date")
        val time = requested?.wireString("time")?.takeIf(timeOfDay::matches)
        fun slot(day: String?, clock: String?): String? {
            if (clock == null || !timeOfDay.matches(clock)) return null
            if (day != null && runCatching { LocalDate.parse(day) }.isFailure) return null
            val label = clock.removePrefix("0").let { if (it.startsWith(":")) "0$it" else it }
            // FX5: Every offered slot carries its date, also on the requested day. It is shown in plain words by [slotText].
            val written = day ?: date
            return if (written == null) label else "$written $label"
        }
        val structured = fields.firstNotNullOfOrNull { it["available_times"] as? JsonArray }.orEmpty().mapNotNull {
            when (it) {
                is JsonObject -> slot(it.wireString("date"), it.wireString("time"))
                is JsonPrimitive -> slot(null, it.contentOrNull)
                else -> null
            }
        }
        val times = structured.ifEmpty {
            offeredSlot.findAll(message.substringAfter("最近可约时段", "").substringBefore("。"))
                .mapNotNull { slot(it.groups[1]?.value, it.groupValues[2]) }.toList()
        }.distinct().take(3)
        val today = (envelope.wireString("server_time") ?: serverTime)?.take(10)
        val detail = if (reason.trimEnd('。') == "这个时段已约满" && date != null && time != null) {
            val day = Regex("(?:下周|周|星期)[一二三四五六日天]|今天|明天|后天").find(intent.words)?.value ?: dayText(date, today)
            "$day ${time.removePrefix("0")} 已约满"
        } else com.superline.core.mcp.safeConfirmationText(reason)
        return ActionReceipt("failed", detail = detail.take(200).trim().takeIf { it.any { ch -> ch in '一'..'鿿' } },
            availableTimes = times, today = today)
    }

    private val datedSlot = Regex("""(\d{4}-\d{2}-\d{2}) (.+)""")
    /** "2026-11-26" as the patient says it: 今天, 明天, or "11 月 26 日". */
    internal fun dayText(iso: String, today: String?): String {
        val day = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
        val now = today?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        return when {
            now != null && day == now -> "今天"
            now != null && day == now.plusDays(1) -> "明天"
            else -> "${day.monthValue} 月 ${day.dayOfMonth} 日"
        }
    }
    internal fun slotText(slot: String, today: String?): String =
        datedSlot.matchEntire(slot)?.let { dayText(it.groupValues[1], today) + " " + it.groupValues[2] } ?: slot

    internal fun fromResult(intent: ActionIntent, result: Part.ToolResult, serverTime: String? = null): ActionReceipt {
        val envelope = parseObject(result.content) ?: return ActionReceipt("unknown")
        val data = envelope["data"] as? JsonObject ?: JsonObject(emptyMap())
        val status = data.wireString("status")
        if (envelope["ok"] != JsonPrimitive(true) || result.isError) {
            val error = envelope["error"] as? JsonObject
            if (intent.tool == "booking_submit" && error?.wireString("code") == "booking_cancelled" &&
                data.wireString("proposal_id") == intent.args.wireString("proposal_id") ||
                intent.tool == "trial_match_start" && error?.wireString("message") == ConfirmFeedback.declined(ConfirmKind.Trial)) return ActionReceipt("declined")
            val failed = error?.wireString("code") in setOf("invalid_argument", "slot_unavailable", "closed", "not_found", "conflict", "unavailable_slot") ||
                error?.wireString("message") in listOf(ConfirmFeedback.Invalid, ConfirmFeedback.NotAccepted, ConfirmFeedback.NoCard)
            if (intent.tool == "booking_propose" && (failed || error?.wireString("closed_reason") != null ||
                    data.wireString("closed_reason") != null)) return bookingRefusal(intent, error, data, envelope, serverTime)
            return ActionReceipt(if (failed) "failed" else "unknown")
        }
        if (data["truncated"] == JsonPrimitive(true)) return ActionReceipt("unknown")
        return when (intent.tool) {
            "reminder_set" -> {
                val id = (data["id"] as? JsonPrimitive)?.takeIf {
                    it.isString && it.content.isNotBlank() || (it.longOrNull ?: 0) > 0
                }?.contentOrNull
                val at = data.wireString("at")?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
                val absolute = intent.args.wireString("at")
                val minutes = (intent.args["in_minutes"] as? JsonPrimitive)?.longOrNull
                val created = data.wireString("created_at") ?: envelope.wireString("server_time")?.takeUnless {
                    status == "already_set" || envelope["duplicate"] == JsonPrimitive(true)
                }
                val origin = created?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
                val wrongDelay = minutes != null && at != null && origin != null &&
                    kotlin.math.abs(java.time.Duration.between(origin.plusMinutes(minutes), at).seconds) > 5
                if (wrongDelay || id == null || at == null || data.wireString("text") != intent.args.wireString("text") ||
                    absolute != null && at.toInstant() != OffsetDateTime.parse(absolute).toInstant()) ActionReceipt("unknown")
                else ActionReceipt(if (status == "already_set") "existing" else "set", id, at.toString())
            }
            "checkin" -> {
                if ("recorded" in data || "existing" in data || "existing_items" in data) return DailyCheckin.receipt(intent, data)
                val rows = (data["facts"] as? JsonArray).orEmpty() + (data["items"] as? JsonArray).orEmpty() + data
                val fact = rows.filterIsInstance<JsonObject>().firstOrNull { row ->
                    row.wireString("point") == "x_pads" && row.wireString("fact_id") != null &&
                        row.wireString("observed_at") == intent.args.wireString("observed_at")
                }
                val value = (fact?.get("value") as? JsonPrimitive)?.intOrNull
                when {
                    value == null || fact == null -> ActionReceipt("unknown")
                    status == "already_recorded" -> ActionReceipt("already_recorded", fact.wireString("fact_id"), value = value)
                    fact["value"] == intent.args["pads"] -> ActionReceipt("recorded", fact.wireString("fact_id"), value = value)
                    else -> ActionReceipt("unknown")
                }
            }
            "booking_propose" -> data.wireString("proposal_id")?.takeIf(ConfirmKind.Proposal.refPattern::matches)
                ?.let { ref ->
                    when (status) {
                        null, "held", "awaiting_confirmation" -> ActionReceipt("proposed", ref)
                        "declined", "cancelled" -> ActionReceipt("declined", ref)
                        "expired" -> ActionReceipt("failed", ref)
                        else -> ActionReceipt("unknown")
                    }
                } ?: ActionReceipt("unknown")
            "booking_submit" -> {
                val ids = data["booking_ids"] as? JsonArray
                if (status == "submitted" && data.wireString("proposal_id") == intent.args.wireString("proposal_id") &&
                    !ids.isNullOrEmpty() && ids.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() })
                    ActionReceipt("booked", data.wireString("proposal_id")) else ActionReceipt("unknown")
            }
            "trial_match_start" -> trial(data, intent.args.wireString("trial_id"), CardMarkers.fromTool(envelope).isNotEmpty(), envelope.wireString("server_time") ?: serverTime)
            else -> ActionReceipt("unknown")
        }
    }

    internal fun trial(data: JsonObject, expected: String?, card: Boolean = false, serverTime: String? = null): ActionReceipt {
        val status = data.wireString("status")
        if (expected == null || data.wireString("trial_id") != expected) return ActionReceipt("unknown")
        if (status == "awaiting_confirmation" && card) return ActionReceipt(status, expected)
        if (status == "already_current" || (data["already"] == JsonPrimitive(true) || data["historical"] == JsonPrimitive(true)) &&
            status == "done") {
            val result = data["result"] as? JsonObject
            val verdict = when (data.wireString("verdict") ?: result?.wireString("verdict")) {
                "eligible", "met" -> "可能符合"
                "ineligible", "not_met" -> "不符合"
                "uncertain", "unknown" -> "待确认"
                else -> null
            }
            if (status == "already_current") {
                val completed = data.wireString("completed_at") ?: data.wireString("finished_at")
                val end = completed?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
                val now = serverTime?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
                val minutes = if (end != null && now != null && !end.isAfter(now)) Duration.between(end, now).toMinutes() else null
                val whenDone = when {
                    minutes == null -> end?.withOffsetSameInstant(ZoneOffset.ofHours(8))?.format(DateTimeFormatter.ofPattern("MM月dd日 HH:mm"))
                    minutes < 1 -> "刚刚"
                    minutes < 60 -> "${minutes}分钟前"
                    minutes < 1440 -> "${minutes / 60}小时前"
                    else -> "${minutes / 1440}天前"
                }
                val summary = data.wireString("result_summary") ?: data.wireString("summary") ?: result?.wireString("summary") ?: verdict
                return ActionReceipt("trial_current", expected, at = whenDone, detail = summary?.take(300))
            }
            return ActionReceipt("trial_existing", expected, detail = verdict)
        }
        val job = data.wireString("job_id")?.takeIf(String::isNotBlank) ?: return ActionReceipt("unknown")
        return if (status in listOf("queued", "running", "done", "failed")) ActionReceipt("trial_$status", job) else ActionReceipt("unknown")
    }

    /** What he asked to remember, repeated back in one short line. */
    private fun rememberedLine(text: String): String? =
        text.trim().trimEnd('。', '.', '！', '!').takeIf { it.isNotEmpty() }?.let { if (it.length > 40) it.take(40) + "…" else it }

    internal fun sentence(intent: ActionIntent, receipt: ActionReceipt): String {
        val target = intent.args.wireString("text").orEmpty()
        return when (receipt.stage) {
            "set", "existing" -> {
                val due = receipt.at?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
                    ?: return "不确定提醒设在几点了。"
                val time = due.withOffsetSameInstant(ZoneOffset.ofHours(8))
                    .format(DateTimeFormatter.ofPattern("MM月dd日 HH:mm"))
                val label = if (receipt.stage == "existing") "这个提醒之前就有" else "提醒好了"
                "$label，$time 提醒你$target。"
            }
            "daily_recorded" -> "记下了，${PatientDates.plain(receipt.at.orEmpty())}：${receipt.detail}。"
            "existing_checkin" -> "${PatientDates.plain(receipt.at.orEmpty())} 记过了：${receipt.detail}。这次没有新的，要改就说“更正”。"
            "already_recorded" -> "这天记过了：用了 ${receipt.value} 片垫子。"
            "recorded" -> "记下了，这天用了 ${receipt.value} 片垫子。"
            "proposed" -> "时间排好了，还没约上，等你确认。"
            "booked" -> "已经约好了。"
            "declined" -> if (intent.tool.startsWith("booking")) "好，那先不约了。" else "好，那先不核对了。"
            "stopped" -> "手机上的这件事停了。"
            "stop_requested" -> "正在停，等手机那边停下来。"
            "handed_off" -> "我在后台办，好了告诉你。"
            "awaiting_confirmation" -> if (PatientActions.repeatTrial(intent.words)) "请在确认卡上再点一次同意。"
                else "这个试验的核对还等你点同意。"
            "trial_queued" -> "这个试验排上队了，等着核对。"
            "trial_running" -> "这个试验正在核对。"
            "trial_existing" -> "这个试验核对过了" + (receipt.detail?.let { "，上次结果是「$it」" } ?: "") +
                "。想重来就跟我说「重新核对」。"
            "trial_current" -> "这个试验${receipt.at.orEmpty()}核对过，资料没变" +
                (receipt.detail?.let { "，结果是${it.trimEnd('。')}" } ?: "") + "。想重来就跟我说「重新核对」。"
            "trial_done" -> "这个试验核对完了。"
            "trial_failed" -> "这个试验没核对成。"
            "memory_forgotten" -> "好，这条忘掉了。"
            "memory_updated" -> receipt.detail?.let { "改好了，现在记的是「${it.take(120).trimEnd('。')}」。" } ?: "改好了。"
            "memory_unchanged" -> "这条本来就是这样。"
            "memory_ambiguous" -> receipt.detail?.let {
                if ("；" in it) "有几条像：$it。是哪一条？"
                else "你说的是不是这条：$it？是的话告诉我，我就${if (intent.tool == MemoryCommands.UPDATE) "改" else "忘掉"}。"
            } ?: "有几条像，是哪一条？"
            "memory_not_found" -> if (intent.tool == MemoryCommands.UPDATE) "没找到你说的这一条，我没记过。" else "我没记过这一条，没有可忘的。"
            "memory_disabled" -> "记忆功能关着，在设置的「记忆与技能」里能打开。"
            "memory_unavailable", "memory_unknown", "memory_missing" ->
                if (intent.tool == MemoryCommands.UPDATE) "这次没改成，再说一次。" else "这次没忘成，再说一次。"
            "Saving" -> rememberedLine(target)?.let { "正在记：$it。" } ?: "正在记。"
            "PendingSync", "Readable" -> rememberedLine(target)?.let { "记下了：$it。" } ?: "记下了。"
            "Disabled" -> "记忆功能关着，在设置的「记忆与技能」里能打开。"
            "Accepted" -> rememberedLine(target)?.let { "记下了：$it。" } ?: "好，记下了。"
            "NotRemembered" -> "这是身体情况上的事，没放进记忆。"
            "Clarify" -> "你想让我记哪件事？"
            "Unavailable" -> "现在记不了，等会儿再试。"
            "missing", "failed" -> when (intent.tool) {
                "reminder_set" -> "这次没设上「$target」的提醒。"
                "remember" -> "这次没记上。"
                MemoryCommands.FORGET -> "这次没忘成，再说一次。"
                MemoryCommands.UPDATE -> "这次没改成，再说一次。"
                "delegate_task" -> "这次没能让手机去办。"
                "booking_propose", "booking_submit" -> buildString {
                    if (receipt.availableTimes.isNotEmpty() && receipt.detail?.trimEnd('。')?.endsWith("已约满") == true) {
                        append(receipt.detail.trimEnd('。').replace("已约满", "约满了")).append("，最近能约 ").append(receipt.availableTimes.joinToString("、") { slotText(it, receipt.today) })
                        append("，约哪个？")
                        return@buildString
                    }
                    append(receipt.detail?.let { it.trimEnd('。', '，', '；') + "。" } ?: "这次没约成。")
                    if (receipt.availableTimes.isNotEmpty()) {
                        append("能约 ").append(receipt.availableTimes.joinToString("、") { slotText(it, receipt.today) }).append("，约哪个？")
                    }
                }
                else -> "这次没办成。"
            }
            else -> if (target.isNotBlank()) "说不准「$target」办成没有。" else "说不准这件事办成没有。"
        }
    }
}
