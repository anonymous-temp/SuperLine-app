package com.superline.core.personal

import com.superline.core.mcp.ConfirmFeedback
import com.superline.core.mcp.ConfirmKind
import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.superline.core.cards.CardMarkers
import com.wangzan101.mika.core.model.Part
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** The journal contains source keys, business identifiers and evidence, never model prose or credentials. */
@Serializable
data class ActionReceipt(val stage: String, val ref: String? = null, val at: String? = null, val value: Int? = null,
    val detail: String? = null, val availableTimes: List<String> = emptyList())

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
    private val claims = listOf("设好了", "设好啦", "已经设", "已设", "设好提醒", "会提醒", "后提醒您", "后提醒你", "后叫您",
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
        "已经保存", "已经记下", "已添加", "已设置", "正在提交", "已经交给手机", "任务已受理") + nativeCardClaims
    private val claimWords = Regex(claims.joinToString("|") { Regex.escape(it) })
    private val cardWords = Regex(nativeCardClaims.joinToString("|") { Regex.escape(it) })
    private val prefixes = claims.flatMap { word -> (1 until word.length).map(word::take) }
        .distinct().sortedByDescending(String::length)
    private val quotes = Regex("""“[^”]*”|「[^」]*」|‘[^’]*’|"[^"]*" """.trimEnd())
    private val clauses = Regex("[，,。！？!?；;\\n]")
    private fun claim(text: String, pattern: Regex = claimWords): Boolean = clauses.split(quotes.replace(text, "")).any { clause ->
        pattern.findAll(clause).any { match ->
            val before = clause.take(match.range.first).trim()
            val after = clause.drop(match.range.last + 1).trim()
            !(after.startsWith("吗") || after.startsWith("呢") ||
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
    private val commitment = Regex("(?:我会|我将|我来|我负责|我这就).{1,30}|交由|交给|着手|排入|排进|办妥|搞定|落实|处理中|办理中|安排中|启动了|" +
        "(?:已(?:经)?|正在|开始|马上|这就|我会|我来|我将|我帮您|我帮你).{0,10}(?:办|安排|处理|跑|核|提交|约|设|保存|记入|登记|打开|取消)")
    private fun unsupported(text: String): Boolean = claim(text) ||
        actionObject.containsMatchIn(quotes.replace(text, "")) && claim(text, commitment)

    internal fun safeTitle(title: String) = title.takeUnless(::unsupported).orEmpty()

    /** Stock task chat has no native card surface for these medical operations. */
    fun stockCardText(text: String, medicalRequest: Boolean): String {
        val medical = medicalRequest || medicalContext.containsMatchIn(text)
        val unsupported = if (medical) claim(text) else "卡" in text && claim(text, cardWords)
        return if (unsupported) "请在小茵对话里办理预约或试验核对。" else text
    }

    private val medicalContext = Regex("临床试验|试验|入组|入选|抽血|采血|验血|复诊|注射|打针|医院|就诊")
    fun medicalCardRequest(text: String): Boolean = medicalContext.containsMatchIn(text)

    private val stopDraft = Regex("停下|取消|停止|暂停|先不.{1,12}了")
    internal fun phoneAdvice(draft: String, active: Int): String {
        val instructions = draft.split(Regex("(?<=[。！？!?\\n])")).map(String::trim)
            .filter { it.isNotEmpty() && !stopDraft.containsMatchIn(it) && !unsupported(it) }
        val status = when (active) {
            0 -> ""
            1 -> "刚才交给手机的那个任务还在进行，要停下吗？"
            else -> "还有多项相关手机任务在进行。要停止哪项，可以在对应任务卡上选择。"
        }
        return (listOf(status) + instructions).filter(String::isNotBlank).joinToString("\n")
            .ifEmpty { "这次没有打开新的手机任务。" }
    }

    internal class Publication(private val hasLiveTask: () -> Boolean = { false }, private val request: String = "") {
        private fun unverified(text: String) = unsupported(text) ||
            hasLiveTask() && claim(text, stopDraft) ||
            actionObject.containsMatchIn(request) && claim(text, commitment)
        private var held = false
        fun preview(text: String): String {
            if (held) return busy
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
        fun finish(text: String, question: String? = null, readAnswer: String? = null): String {
            val unsupported = unverified(text) || question != null && "这轮没有可核实的办理结果" in text
            if (!unsupported) return text
            if (question == null) return "这轮没有可核实的办理结果。"
            if (!readAnswer.isNullOrBlank()) return readAnswer
            // Only an independent memory answer can survive removal of an unsupported write claim.
            // Other clauses may depend on it (for example, instructions to attend a nonexistent booking).
            if ("记" in question || "喜欢" in question) {
                val preference = Regex("(?:^|[，,。！!；;\\n])\\s*((?:您|你)(?:喜欢|爱听|平时喜欢)[^，,。！？!?；;\\n]+)")
                    .findAll(text).map { it.groupValues[1] }.firstOrNull { !unverified(it) }
                if (preference != null) return "$preference。"
            }
            return if ("记" in question) "目前我无法确认之前的保存状态。" else "目前查不到可以确认这件事的记录。"
        }
    }

    /** A read can establish an existing preference or run, never a new write in this turn. */
    internal fun readAnswer(question: String, tool: String, result: Part.ToolResult): String? {
        if (result.isError) return null
        val envelope = parseObject(result.content) ?: return null
        // The managed recall_history adapter returns server recall text in this field.
        // Local transcript search uses "history", which cannot attest to a saved preference.
        if (tool == "recall_history" && ("记" in question || "喜欢" in question)) {
            return envelope.wireString("memory")?.takeIf(String::isNotBlank)?.let { "此前的记忆查询结果是“${it.take(600).trimEnd('。')}”。" }
        }
        if (envelope["ok"] != JsonPrimitive(true)) return null
        val data = envelope["data"] as? JsonObject ?: return null
        if (data["truncated"] == JsonPrimitive(true)) return null
        if (tool == "mem_recall" && ("记" in question || "喜欢" in question)) {
            val items = (data["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .mapNotNull { it.wireString("text") }.filter(String::isNotBlank)
            if (items.isNotEmpty()) return "之前的记忆里有" + items.take(3).joinToString("、") { "“${it.take(200).trimEnd('。')}”" } + "。"
        }
        if (tool == "trial_match_result" && "核对" in question) {
            val rows = (data["runs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val id = rows.map { it.wireString("trial_id") }.distinct().singleOrNull() ?: return null
            val asked = PatientActions.trialId.findAll(question).map { it.value }.toSet()
            if (asked.isNotEmpty() && asked != setOf(id)) return null
            val latest = rows.first()
            if (latest["historical"] == JsonPrimitive(true)) return null
            val stage = trial(latest, id)
            if (stage.stage.startsWith("trial_")) return sentence(ActionIntent("", 0, tool), stage)
        }
        return null
    }

    private val timeOfDay = Regex("(?:[01]?[0-9]|2[0-3]):[0-5][0-9]")
    private fun bookingRefusal(error: JsonObject?, data: JsonObject): ActionReceipt {
        val fields = listOfNotNull(error, error?.get("details") as? JsonObject, data)
        val reason = fields.firstNotNullOfOrNull { it.wireString("closed_reason") }
            ?: error?.wireString("message")
        val detail = reason?.let { com.superline.core.mcp.safeConfirmationText(it) }
        val times = fields.firstNotNullOfOrNull { it["available_times"] as? JsonArray }.orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(timeOfDay::matches) }.distinct().take(3)
        return ActionReceipt("failed", detail = detail?.take(200)?.trim()?.takeIf { it.any { ch -> ch in '一'..'鿿' } },
            availableTimes = times)
    }

    internal fun fromResult(intent: ActionIntent, result: Part.ToolResult): ActionReceipt {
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
                    data.wireString("closed_reason") != null)) return bookingRefusal(error, data)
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
            "trial_match_start" -> trial(data, intent.args.wireString("trial_id"), CardMarkers.fromTool(envelope).isNotEmpty())
            else -> ActionReceipt("unknown")
        }
    }

    internal fun trial(data: JsonObject, expected: String?, card: Boolean = false): ActionReceipt {
        val status = data.wireString("status")
        if (expected == null || data.wireString("trial_id") != expected) return ActionReceipt("unknown")
        if (status == "awaiting_confirmation" && card) return ActionReceipt(status, expected)
        if ((data["already"] == JsonPrimitive(true) || data["historical"] == JsonPrimitive(true)) &&
            status == "done") {
            val result = data["result"] as? JsonObject
            val verdict = when (data.wireString("verdict") ?: result?.wireString("verdict")) {
                "eligible" -> "初步符合"
                "ineligible" -> "不符合"
                "uncertain", "unknown" -> "待确认"
                else -> null
            }
            return ActionReceipt("trial_existing", expected, detail = verdict)
        }
        val job = data.wireString("job_id")?.takeIf(String::isNotBlank) ?: return ActionReceipt("unknown")
        return if (status in listOf("queued", "running", "done", "failed")) ActionReceipt("trial_$status", job) else ActionReceipt("unknown")
    }

    internal fun sentence(intent: ActionIntent, receipt: ActionReceipt): String {
        val target = intent.args.wireString("text").orEmpty()
        return when (receipt.stage) {
            "set", "existing" -> {
                val due = receipt.at?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
                    ?: return "暂时无法确认提醒时间。"
                val time = due.withOffsetSameInstant(ZoneOffset.ofHours(8))
                    .format(DateTimeFormatter.ofPattern("MM月dd日 HH:mm"))
                val label = if (receipt.stage == "existing") "已有提醒" else "提醒已设好"
                "$label，$time 提醒您$target。"
            }
            "already_recorded" -> "这天已有记录，用了${receipt.value}片垫子。"
            "recorded" -> "已记入病程，这天用了${receipt.value}片垫子。"
            "proposed" -> "预约方案已生成，尚未确认提交。"
            "booked" -> "已经约好了。"
            "declined" -> if (intent.tool.startsWith("booking")) "好，那先不约了。" else "好，那先不核对了。"
            "stopped" -> "这项手机任务已停止。"
            "stop_requested" -> "已请求停止这项手机任务，正在等手机确认。"
            "handed_off" -> "已交给手机任务，结果出来后可在活动里查看。"
            "awaiting_confirmation" -> if (PatientActions.repeatTrial(intent.words)) "请在同意卡上再次确认这项试验的核对。"
                else "这项试验核对还在等您确认。"
            "trial_queued" -> "这项试验核对已排队。"
            "trial_running" -> "这项试验正在核对。"
            "trial_existing" -> "这项试验已经核对过" + (receipt.detail?.let { "，上次结果为“$it”" } ?: "") +
                "。要重新核对，需要您在同意卡上再确认一次。"
            "trial_done" -> "这项试验的核对已完成。"
            "trial_failed" -> "这项试验的核对失败了。"
            "Saving" -> "正在保存您的偏好。"
            "PendingSync" -> "已接收您的偏好，正在等待同步。"
            "Disabled" -> "长期记忆已关闭，可在记忆与技能里开启。"
            "Accepted" -> "已接收您的偏好。"
            "Readable" -> "已记住，可以在“我的记忆”里查看。"
            "NotRemembered" -> "这条属于病程记录，本次没有存为偏好。"
            "Clarify" -> "请明确告诉我要记住哪一项。"
            "Unavailable" -> "长期记忆当前不可用。"
            "missing", "failed" -> when (intent.tool) {
                "reminder_set" -> "这次没设上“$target”的提醒。"
                "remember" -> "这次没能保存这条偏好。"
                "delegate_task" -> "这次没能启动手机任务。"
                "booking_propose", "booking_submit" -> buildString {
                    append(receipt.detail?.let { it.trimEnd('。', '，', '；') + "。" } ?: "这次没约成。")
                    if (receipt.availableTimes.isNotEmpty()) {
                        append("可以约").append(receipt.availableTimes.joinToString("、")).append("，要约哪个？")
                    }
                }
                else -> "这次没办成。"
            }
            else -> if (target.isNotBlank()) "暂时无法确认“$target”的办理结果。" else "暂时无法确认这项请求的办理结果。"
        }
    }
}
