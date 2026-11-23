package com.superline.core.personal

import com.superline.core.mcp.wireString
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Only the date, service and offered times from an actual scheduling exchange survive the turn. */
@Serializable
data class ScheduleEvidence(val date: String, val service: String? = null, val times: List<String> = emptyList(),
    val services: Set<String> = emptySet())

internal object ScheduleBinding {
    private const val digits = "[0-9零〇一二两三四五六七八九十]+"
    private val dates = Regex("""\d{4}-\d{2}-\d{2}|(?:($digits)月)?($digits)[号日]|大后天|今天|今早|今晚|明天|明早|明晚|后天|(?:下下|下|本|这)?(?:周|星期|礼拜)[一二三四五六日天]""")
    private val vague = Regex("开诊日|工作日|换一天|另一天|其他日子|过几天|改天|最近几天|月底|月初|周末|下个?月|下旬|上旬|中旬|(?:周|星期|礼拜)(?![一二三四五六日天])")
    fun withoutDates(raw: String, words: String = Recognition.fold(raw)) = dates.replace(words, " ")
    private val weekdays = "一二三四五六日天"
    private fun number(s: String) = parseQuantity(s)?.intValueExact()

    /** A mentioned but ambiguous/invalid date must never fall back to an earlier receipt. */
    fun date(raw: String, today: LocalDate?, previous: ScheduleEvidence? = null, words: String = Recognition.fold(raw)): LocalDate? {
        if (Regex("上+(?:周|星期|礼拜)|(?:上|下|本|这)个?月|去年|明年|[0-9一二〇零三四五六七八九]年").containsMatchIn(words)) return null
        val matches = dates.findAll(words).map { it.value }.toList()
        if (vague.containsMatchIn(dates.replace(words, ""))) return null
        if (matches.isEmpty()) {
            if (previous == null) return null
            val time = PatientActions.explicitTime(words)?.removePrefix("0")
            val datesOffered = previous.times.filter { time != null && it.substringAfterLast(' ').removePrefix("0") == time }
                .map { if (' ' in it) it.substringBefore(' ') else previous.date }.distinct()
            val day = if (datesOffered.isEmpty()) previous.date else datesOffered.singleOrNull() ?: return null
            return runCatching { LocalDate.parse(day) }.getOrNull()
        }
        return runCatching {
            matches.map { day ->
                if ('-' in day) LocalDate.parse(day) else {
                    val anchor = today ?: return null
                    when {
                        day in setOf("今天", "今早", "今晚") -> anchor
                        day in setOf("明天", "明早", "明晚") -> anchor.plusDays(1)
                        day == "后天" -> anchor.plusDays(2)
                        day == "大后天" -> anchor.plusDays(3)
                        day.any { it in "周星期拜" } -> {
                            val weekday = DayOfWeek.of(weekdays.indexOf(day.last()).coerceAtMost(6) + 1)
                            val weeks = when {
                                day.startsWith("下下") -> 2L
                                day.startsWith("下") -> 1L
                                day.startsWith("本") || day.startsWith("这") -> 0L
                                else -> return@map anchor.with(TemporalAdjusters.nextOrSame(weekday))
                            }
                            anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(weeks).plusDays(weekday.value - 1L)
                        }
                        else -> {
                            val parts = day.dropLast(1).split("月")
                            val month = if (parts.size == 2) number(parts.first()) ?: return null else anchor.monthValue
                            val result = LocalDate.of(anchor.year, month, number(parts.last()) ?: return null)
                            if (result >= anchor) result else if (parts.size == 2) LocalDate.of(anchor.year + 1, month, result.dayOfMonth)
                            else anchor.plusMonths(1).withDayOfMonth(result.dayOfMonth)
                        }
                    }
                }
            }.distinct().singleOrNull()
        }.getOrNull()
    }

    private val serviceNames = mapOf(
        "lab" to Regex("抽血|采血|验血"), "inject" to Regex("打针|注射"), "clinic" to Regex("复诊|门诊|挂号")
    )
    fun services(raw: String, previous: ScheduleEvidence?, words: String = Recognition.fold(raw)) =
        serviceNames.mapNotNull { (service, pattern) -> pattern.find(words)?.let { it.range.first to service } }
            .sortedBy { it.first }.map { it.second }.toSet().ifEmpty {
                previous?.services.orEmpty().ifEmpty { setOfNotNull(previous?.service) }
            }
    private val clock = Regex("(?:[01]?[0-9]|2[0-3]):[0-5][0-9]")

    private val earliest = Regex("(?:最早|第一(?:个|档|班)?)(?:的)?(?:号|时段|班|档)?")
    private val period = Regex("上午|早上|早晨|下午")
    private val slotChoice = Regex("^(?:(?:就|请)?(?:约|选|定|要)?(?:当天|那天)?(?:上午|早上|早晨|下午)?的?)" +
        earliest.pattern + "(?:吧|就行)?$")
    // Super-Line: The department of the only clinic and a restatement of the requested half-day add no constraint.
    private val bookingWords = Regex("预约|抽血|采血|验血|打针|注射|复诊|门诊|挂号|泌尿(?:外)?科|只(?:看|要|约)|(?:这|那)个?时(?:间)?段|时段|" +
        "请|出方案|那天|当天|帮我|给我|替我|就行|以及|然后|再|先|[就约选定要的和与号吧、，,。\\s]")
    fun earliestChoice(raw: String, words: String = Recognition.fold(raw)) = slotChoice.matches(words.trim().trimEnd('。', '！', '!'))

    // FX6C: "就约早上第一个号" may open with an acknowledgement or "那就"; the choice itself is the same.
    private val followLead = Regex("^(?:好的?|行|嗯)?[，,、\\s]*(?:那么?|还是)?")
    fun followChoice(words: String) = followLead.replaceFirst(words.trim(), "")
    fun earliestFollowUp(raw: String, words: String = Recognition.fold(raw)) = earliestChoice(followChoice(words))
    fun withoutPeriod(words: String) = period.replace(words, "")

    // FX6C: A plain yes to the assistant's own confirmation question ("约11月24日周二上午泌尿外科复诊，对吧？").
    private val affirmation = Regex("^(?:(?:对|对的|对啊|对呀|是|是的|是啊|没错|嗯|嗯嗯|好|好的|行|可以|确认|没问题|就这样|就这个|约吧)[，,、。！!\\s]*)+$")
    private val confirmationTail = Regex("[，,\\s]*(?:对吧|对吗|对不对|是吗|是不是|没错吧|可以吗|行吗|好吗)[？?]$")
    fun affirmative(raw: String, words: String = Recognition.fold(raw)) = affirmation.matches(words.trim())
    /** What the question asked him to confirm, or null when it is not a yes/no confirmation. */
    fun confirmationBody(question: String): String? = confirmationTail.find(question.trim())
        ?.let { question.trim().substring(0, it.range.first).trim() }?.takeIf { it.length in 2..80 }
    fun flexibleTime(words: String, services: Set<String>): Boolean {
        if (!earliest.containsMatchIn(words) && !period.containsMatchIn(words) && services.size < 2) return false
        // Preserve unrecognized constraints such as a named doctor, a time range or a latest slot.
        val residual = earliest.replace(period.replace(withoutDates(words), ""), "")
        return bookingWords.replace(residual, "").isBlank()
    }

    /**
     * The first regular slot of the requested half-day. When the receipt shows no free slot there, proposing it lets the
     * hospital say why (no clinic that half-day, or fully booked) and return the nearest bookable times.
     */
    fun periodStart(data: JsonObject, service: String, words: String): String? {
        val afternoon = period.findAll(words).map { it.value == "下午" }.distinct().singleOrNull() ?: return null
        val hours = (data["services"] as? JsonObject)?.get(service) as? JsonObject ?: return null
        if (hours["open"] == JsonPrimitive(false)) return null
        val grid = (hours["times"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: listOfNotNull(hours.wireString("opens"), hours.wireString("last_slot"))
        return grid.filter { clock.matches(it) }.map { it.padStart(5, '0') }.filter { (it >= "12:00") == afternoon }.minOrNull()
    }

    fun periodWord(raw: String, words: String = Recognition.fold(raw)) = period.find(words)?.value?.let { if (it == "下午") "下午" else "上午" }
    fun dayWord(raw: String, words: String = Recognition.fold(raw)) = Regex("(?:下下|下|本|这)?(?:周|星期|礼拜)[一二三四五六日天]|大后天|今天|明天|后天").find(words)?.value

    fun availableProposal(data: JsonObject, date: LocalDate, services: Set<String>, words: String): JsonObject? {
        if (data.wireString("date") != date.toString() || data["truncated"] == JsonPrimitive(true)) return null
        val available = data["available_times"] as? JsonObject ?: return null
        val requestedPeriod = period.findAll(words).map { it.value == "下午" }.distinct().toList()
        if (requestedPeriod.size > 1) return null
        var previous = ""
        val items = mutableListOf<JsonObject>()
        for (service in services) {
            val slots = available[service] as? JsonArray ?: return null
            val time = slots.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                .filter { clock.matches(it) }.map { it.padStart(5, '0') }
                .filter { it > previous && (requestedPeriod.isEmpty() || (it >= "12:00") == requestedPeriod.single()) }
                .minOrNull() ?: return null
            items += buildJsonObject { put("service", service); put("date", date.toString()); put("time", time) }
            previous = time
        }
        return buildJsonObject { put("items", JsonArray(items)) }
    }

    fun times(data: JsonObject, date: String, service: String?): List<String> {
        val found = linkedSetOf<String>()
        fun visit(node: JsonElement, available: Boolean) {
            when (node) {
                is JsonPrimitive -> if (available && clock.matches(node.content)) found += node.content
                is JsonArray -> node.forEach { visit(it, available) }
                is JsonObject -> {
                    if (node.wireString("date")?.let { it != date } == true ||
                        service != null && node.wireString("service")?.let { it != service } == true ||
                        node["available"] == JsonPrimitive(false) || node["open"] == JsonPrimitive(false) ||
                        node.wireString("status") in setOf("closed", "full", "booked")) return
                    val remaining = (node["remaining"] as? JsonPrimitive)?.intOrNull
                    if (remaining != null && remaining <= 0) return
                    val open = available || node["available"] == JsonPrimitive(true) || node["open"] == JsonPrimitive(true) ||
                        node.wireString("status") in setOf("available", "open") || remaining != null
                    node.forEach { (key, value) ->
                        when {
                            key in setOf("available_times", "open_times", "open_slots", "times") -> visit(value, true)
                            open && key == "time" -> visit(value, true)
                            key in setOf("closed", "unavailable_times", "booked") -> Unit
                            key in setOf("lab", "inject", "clinic") && service != null && key != service -> Unit
                            value is JsonObject || value is JsonArray -> visit(value, available)
                        }
                    }
                }
            }
        }
        visit(data, false)
        return found.toList()
    }

    fun bookingArgs(args: JsonObject, date: LocalDate, time: String, services: Set<String>): JsonObject? {
        val items = args["items"] as? JsonArray ?: return null
        if (items.size != services.size) return null
        if (services.size > 1 && items.map { (it as? JsonObject)?.wireString("service") }.toSet() != services) return null
        val bound = items.map {
            val item = it as? JsonObject ?: return null
            JsonObject(item + buildJsonObject {
                put("date", date.toString())
                put("time", time)
                services.singleOrNull()?.let { put("service", it) }
            })
        }
        return JsonObject(args + ("items" to JsonArray(bound)))
    }
}
