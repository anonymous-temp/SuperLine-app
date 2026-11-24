package com.superline.core.personal

import com.superline.core.mcp.safeConfirmationText
import com.wangzan101.mika.core.cap.mcp.McpResult
import java.math.BigDecimal
import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate
import kotlinx.serialization.json.*

data class PatientWriteTurn(val messageId: String, val words: String, val today: LocalDate?)

private const val SOURCE_LIMIT = 200
private val fullDate = Regex("""(?<!\d)(\d{4})[-年/](\d{1,2})[-月/](\d{1,2})(?:日|号)?(?!\d)""")
private val monthDay = Regex("""(\d{1,2})月(\d{1,2})[日号]""")
private val relativeDate = Regex("大前天|前天|前晚|昨天|昨日|昨早|昨晚|昨夜|今天|今日|今早|今晨|今晚")
private val clauseBreak = Regex("""[，,。；;！？!?、\n\r]+""")
private val uncertain = Regex("明天|后天|打算|计划|预计|可能|如果|也许|好像|差不多|大约|左右|至少|不到|不超过|[？?<>≤≥]")
private val negation = Regex("没有|没|不是|不曾|不再|未|无|不要|不用|不|(?i:\\b(?:no|not|never)\\b)")
private val zeroReport = Regex("没(?:有)?(?:用|起|练)|未(?:用|起|练)|不用|(?:没有|无)(?:夜尿|起夜)")
private val totalPsaWords = Regex("(?<![A-Za-z])(?:t[- ]?PSA|(?<!游离)PSA)(?![A-Za-z])|总前列腺特异性抗原", RegexOption.IGNORE_CASE)
private val thousandsSeparator = Regex("""(?<=\d),(?=\d{3}(?:\D|$))""")
private val number = Regex("""[+-]?\d+(?:\.\d+)?|[零〇一二两三四五六七八九十百千万]+(?:点[零〇一二两三四五六七八九]+)?|半""")
private val padWords = Regex("垫|尿裤|(?:用|换)[^吃服]{0,8}片|^\\s*[零〇一二两三四五六七八九十0-9]+片\\s*$")
private val nightWords = Regex("起夜|起了?[^夜]{1,8}(?:回|次|趟)夜|夜尿|夜里.{0,12}(?:起|尿|厕所)|夜间.{0,12}(?:起|尿|厕所)|(?:晚上|昨晚|昨夜).{0,12}(?:起|尿|厕所)")
private val exerciseWords = Regex("盆底|凯格尔|提肛|(?:^|今天|昨天|前天)(?:做|练)?了?[零〇一二两三四五六七八九十0-9]+组\\s*$")

// A check-in sentence joins several observations and may open with the instruction or the label ("记一下：", "今天打卡，").
private val checkinPieces = Regex("[，,。；;、：:\\n]+|并且|然后|以及|(?:还|和)(?=(?:用|换|起|练|做|夜里|夜间|起夜|盆底))")
private val checkinInstruction = Regex("^(?:请|帮我|麻烦)?(?:记一下|记下来|记下|记住|记录|记入|记到|记上|记)(?:[，,：:\\s]*)")
private val checkinLabel = Regex("^(?:(?:今天|今日|今早|今晨|今晚|昨天|昨日|前天)(?:的)?)?(?:日常)?打卡(?:记录)?[，,：:\\s]*")

private fun checkinClauses(text: String): List<String> = checkinPieces.split(text).map { piece ->
    checkinLabel.replaceFirst(checkinInstruction.replaceFirst(piece.trim(), ""), "").trim()
}.filter(String::isNotBlank)

internal val patientRecordTools = setOf("checkin", "ledger_add")

internal fun clarificationRequired() = McpResult(buildJsonObject {
    put("ok", false)
    putJsonObject("error") {
        put("code", "clarification_required")
        put("message", "本轮原话和待记录的数值、日期或描述无法核对。请先向患者澄清，收到答复后再写入。")
    }
}.toString(), isError = true)

/** Only the current patient message is a provenance source. It can itself contain a pasted report line. */
internal fun bindPatientRecord(name: String, args: JsonObject, turn: PatientWriteTurn): JsonObject? {
    val quote = safeConfirmationText(turn.words)
    if (quote.isBlank() || quote.codePointCount(0, quote.length) > SOURCE_LIMIT) return null
    val text = Normalizer.normalize(quote, Normalizer.Form.NFKC)
    if (uncertain.containsMatchIn(text)) return null
    val date = observedDate(text, turn.today) ?: return null
    if ("observed_at" in args && (date == JsonNull || args["observed_at"] != date)) return null

    // Keep date numbers out of value checks. Relative words are still useful context for nocturia.
    val quantities = thousandsSeparator.replace(monthDay.replace(fullDate.replace(text, " "), " "), "")
    val clauses = if (name == "checkin") checkinClauses(quantities) else clauseBreak.split(quantities).filter(String::isNotBlank)
    val supported = if (name == "checkin") checkinMatches(args, clauses) else ledgerMatches(args, clauses)
    if (!supported) return null
    return JsonObject((args - "source_text") + buildMap {
        put("source_text", JsonPrimitive(quote))
        if (date != JsonNull) put("observed_at", date)
    })
}

// JsonNull represents a message with no date. Null represents an unresolved or conflicting date.
private fun observedDate(text: String, today: LocalDate?): JsonPrimitive? {
    val dates = mutableSetOf<LocalDate>()
    fun datesFrom(pattern: Regex, input: String, year: (MatchResult) -> Int?) {
        for (match in pattern.findAll(input)) {
            val resolvedYear = year(match) ?: throw DateTimeException("Missing server year")
            val (month, day) = match.groupValues.takeLast(2).map(String::toInt)
            dates += LocalDate.of(resolvedYear, month, day)
        }
    }
    return try {
        datesFrom(fullDate, text) { it.groupValues[1].toInt() }
        datesFrom(monthDay, fullDate.replace(text, " ")) { today?.year }
        for (match in relativeDate.findAll(text)) {
            val anchor = today ?: return null
            val days = when (match.value) {
                "大前天" -> 3L
                "前天", "前晚" -> 2L
                "昨天", "昨日", "昨早", "昨晚", "昨夜" -> 1L
                else -> 0L
            }
            dates += anchor.minusDays(days)
        }
        when (dates.size) {
            0 -> JsonNull
            1 -> dates.single().takeUnless { today != null && it.isAfter(today) }?.let { JsonPrimitive(it.toString()) }
            else -> null
        }
    } catch (_: DateTimeException) {
        null
    }
}

private fun checkinMatches(args: JsonObject, clauses: List<String>): Boolean {
    val fields = mapOf("pads" to padWords, "nocturia" to nightWords, "pfmt_sets" to exerciseWords)
    val counts = fields.filterKeys(args::containsKey)
    return (counts.isNotEmpty() || "symptoms" in args) &&
        counts.all { (key, context) ->
            val value = args[key] as? JsonPrimitive
            val count = value?.takeUnless { it.isString }?.intOrNull
            count != null && count >= 0 && quantityMatches(BigDecimal(count), clauses.filter(context::containsMatchIn), allowZeroReport = true)
        } &&
        ("symptoms" !in args || (args["symptoms"] as? JsonPrimitive)?.takeIf { it.isString && it.content.length <= 80 }
            ?.content?.split("，")?.all { literalMatches(JsonPrimitive(it), clauses) } == true)
}

private fun ledgerMatches(args: JsonObject, clauses: List<String>): Boolean {
    val point = (args["point"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
    val value = args["value"]
    val context = when (point) {
        "x_pads" -> padWords
        "x_nocturia" -> nightWords
        "x_pfmt_sets" -> exerciseWords
        "x_tpsa" -> totalPsaWords
        else -> null
    }
    val relevant = if (context == null) clauses else clauses.filter(context::containsMatchIn)
    val numeric = (value as? JsonPrimitive)?.contentOrNull?.toBigDecimalOrNull()
    return if (numeric == null) literalMatches(value, clauses)
    else quantityMatches(numeric, relevant, allowZeroReport = context in listOf(padWords, nightWords, exerciseWords))
}

private fun literalMatches(value: JsonElement?, clauses: List<String>): Boolean {
    val literal = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf(String::isNotEmpty) ?: return false
    val normalized = Normalizer.normalize(literal, Normalizer.Form.NFKC)
    val matching = clauses.filter { normalized in it }
    // A literal inside a denied statement is not the patient's affirmation of that literal.
    return matching.isNotEmpty() && matching.all { clause ->
        !negation.containsMatchIn(clause.substringBefore(normalized))
    }
}

private fun quantityMatches(expected: BigDecimal, clauses: List<String>, allowZeroReport: Boolean): Boolean {
    if (clauses.isEmpty()) return false
    val quantities = mutableListOf<BigDecimal>()
    for (clause in clauses) {
        val values = number.findAll(clause).mapNotNull { parseQuantity(it.value) }.toList()
        if (negation.containsMatchIn(clause)) {
            if (!allowZeroReport || values.isNotEmpty() || !zeroReport.containsMatchIn(clause)) return false
            quantities += BigDecimal.ZERO
        } else quantities += values
    }
    return quantities.isNotEmpty() && quantities.all { it.compareTo(expected) == 0 }
}

private fun parseQuantity(raw: String): BigDecimal? {
    raw.toBigDecimalOrNull()?.let { return it }
    if (raw == "半") return BigDecimal("0.5")
    val digits = mapOf('零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
    fun integer(text: String): Int {
        if (text.all { it in digits }) return text.map { digits.getValue(it) }.joinToString("").toInt()
        var sum = 0
        var digit = 0
        for (character in text) {
            when (character) {
                '十' -> { sum += digit.coerceAtLeast(1) * 10; digit = 0 }
                '百' -> { sum += digit.coerceAtLeast(1) * 100; digit = 0 }
                '千' -> { sum += digit.coerceAtLeast(1) * 1000; digit = 0 }
                else -> digit = digits.getValue(character)
            }
        }
        return sum + digit
    }
    val whole = raw.substringBefore('点')
    val sections = whole.split('万', limit = 2)
    return runCatching {
        val numerator = if (sections.size == 1) integer(whole) else
            integer(sections[0]) * 10_000 + sections[1].takeIf(String::isNotEmpty).orEmpty().let { if (it.isEmpty()) 0 else integer(it) }
        val fraction = raw.substringAfter('点', "").map { digits.getValue(it) }.joinToString("")
        if (fraction.isEmpty()) BigDecimal(numerator) else BigDecimal("$numerator.$fraction")
    }.getOrNull()
}
