package com.superline.core.cards

import java.net.URI
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.*

data class CardSection(val label: String? = null, val values: List<String>)
data class CardSource(val name: String, val date: String, val url: String?)
data class RecoveryPoint(val week: Double, val pads: Double)
data class RecoveryBand(val label: String, val median: List<Double>, val low: List<Double>, val high: List<Double>)

/** One drawn comparison of a news item: every value was checked by the server to appear in the source text. */
data class NewsFigure(val label: String, val unit: String, val values: List<Pair<String, Double>>, val texts: List<String>)
data class NewsFacts(val kind: String?, val design: String?, val n: Int?, val figures: List<NewsFigure>) {
    val chips get() = listOfNotNull(design, n?.let { "$it 人" })
}

/** What a trial card draws: chips, the criteria counts as a bar, and what is still missing. */
data class TrialVisual(
    val chips: List<String>, val place: String?, val pass: Int, val unknown: Int, val blocks: Int,
    val checked: Boolean, val missing: List<String>,
) {
    val total get() = pass + unknown + blocks
}

/** One line of a lab report: the value as the report writes it, its flag, and his earlier values for a small trend line. */
data class LabRow(
    val name: String, val value: String, val unit: String, val reference: String?, val flag: String,
    val history: List<Pair<String, Double>>, val current: Double?, val last: String?,
)

/** A lab report at a glance: where and when it is from, and each item with its trend. */
data class LabPanel(val source: String?, val date: String?, val rows: List<LabRow>) {
    val flagged get() = rows.count { it.flag.isNotEmpty() }
}

data class RecoveryCard(
    val weeks: List<Double>,
    val current: RecoveryBand,
    val scenario: RecoveryBand?,
    val goal: Double?,
    val start: RecoveryPoint?,
    val history: List<RecoveryPoint>,
) {
    val bands get() = listOfNotNull(current, scenario)
    fun summary(): List<String> = buildList {
        start?.let { add("起点：第 ${it.week.display()} 周，每天 ${it.pads.display()} 片尿垫") }
        goal?.let { add("目标：每天 ${it.display()} 片尿垫") }
        if (history.isNotEmpty()) add("之前记的：" + history.joinToString("；") { "第 ${it.week.display()} 周 ${it.pads.display()} 片" })
        bands.forEach {
            add("${it.label} · 第 ${weeks.last().display()} 周大约每天 ${it.median.last().display()} 片（${it.low.last().display()} 到 ${it.high.last().display()} 片）")
        }
    }
}

data class CardDto(
    val id: String,
    val title: String,
    val sections: List<CardSection>,
    val recovery: RecoveryCard? = null,
    val source: CardSource? = null,
    val bookingProposalId: String? = null,
    val trialPlain: String? = null,
    val trialFitLabel: String? = null,
    val bookingReceiptIds: Set<String> = emptySet(),
    val news: NewsFacts? = null,
    val trialVisual: TrialVisual? = null,
    val lab: LabPanel? = null,
) {
    fun plainText() = buildList {
        add(title)
        recovery?.let { addAll(it.summary()) }
        trialPlain?.let(::add)
        trialFitLabel?.let(::add)
        news?.let { facts ->
            listOfNotNull(facts.kind, *facts.chips.toTypedArray()).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(" · ")) }
            facts.figures.forEach { fig ->
                add(fig.label + "：" + fig.values.indices.joinToString("，") { i ->
                    listOf(fig.values[i].first, fig.texts[i] + fig.unit).filter(String::isNotBlank).joinToString(" ")
                })
            }
        }
        trialVisual?.let { v ->
            (v.chips + listOfNotNull(v.place)).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(" · ")) }
            if (v.checked) add("符合 ${v.pass} 条 · 待确认 ${v.unknown} 条 · 不符合 ${v.blocks} 条")
            if (v.missing.isNotEmpty()) add("还缺：" + v.missing.joinToString("、"))
        }
        lab?.let { panel ->
            listOfNotNull(panel.source, panel.date).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(" · ")) }
            panel.rows.forEach { row ->
                add(buildString {
                    append(row.name).append("：").append(row.value)
                    if (row.unit.isNotBlank()) append(" ").append(row.unit)
                    when (row.flag) { "↑" -> append(" 偏高"); "↓" -> append(" 偏低") }
                    row.reference?.let { append("（参考 ").append(it).append("）") }
                    append("；上次：").append(row.last ?: "还没有记录")
                })
            }
        }
        sections.forEach { section ->
            section.label?.let(::add)
            addAll(section.values)
        }
        source?.let { add(listOfNotNull("出处：${it.name}", it.date, it.url).joinToString(" · ")) }
    }.joinToString("\n")

    companion object {
        /** The most sentences a news card's summary may have. */
        const val MAX_NEWS_SENTENCES = 8

        fun decode(expectedId: String, root: JsonObject): CardDto {
            val id = root.text("card_id")
            require(id == expectedId && CardReference.valid(id))
            require(OffsetDateTime.parse(root.text("created_at")).offset == ZoneOffset.ofHours(8))
            val title = root.text("title")
            val data = root.obj("data")
            fun contents(vararg sections: CardSection, source: CardSource? = null) =
                CardDto(id, title, sections.toList(), source = source)
            return when (root.text("type")) {
                "chart.recovery" -> CardDto(id, title, emptyList(), recovery(data))
                "confirm.booking" -> {
                    val bookingItems = data.objects("items")
                    val items = bookingItems.map { item ->
                        item.text("service")
                        section(item.text("label"), item.text("date") + " " + item.text("time"),
                            item.text("place"))
                    }
                    val reminders = bookingItems.map { it.text("prep", empty = true) }.filter(String::isNotBlank).distinct()
                    CardDto(id, title, items + section(null, "在医院大约待 ${data.number("total_on_site_min_est").display()} 分钟") +
                        CardSection("提醒", reminders), bookingProposalId = data.text("proposal_id"))
                }
                "confirm.trial" -> {
                    contents(section("登记号", data.text("trial_id")),
                        section(data.text("title").takeIf { it != title }, data.text("what_happens"),
                        "大约要 ${data.number("duration_min_est").display()} 分钟"))
                }
                "push.news" -> {
                    data.text("item_id")
                    // A short news summary: one to eight sentences, each a paragraph.
                    val sentences = data.strings("sentences").also { require(it.size in 1..MAX_NEWS_SENTENCES) }
                    val origin = data.obj("source")
                    val source = CardSource(origin.text("name"), origin.text("date"), safeLink(origin.text("url")))
                    CardDto(id, title, listOf(CardSection(values = sentences)), source = source, news = newsFacts(data))
                }
                "push.trial" -> {
                    data.text("trial_id")
                    val match = data["match"] as? JsonObject
                    val plain = data.optionalText("plain")?.replace(Regex("""\s+"""), " ")
                    val fitStatus = data.optionalText("fit_status")
                    val matchLabel = match?.optionalText("label")
                    val blocks = match?.get("blocks")
                    val questions = (data["open_questions"] as? JsonArray) ?: match?.get("open_questions")
                    val v2 = listOf("plain", "fit_status", "match", "open_questions").any(data::containsKey)
                    val sections = buildList {
                        if (v2) {
                            add(CardSection("不符合的地方", trialRows(blocks, "label", "text", "criterion")))
                            add(CardSection("还需要补的资料", trialRows(questions, "question", "label", "text", "needs")))
                        } else {
                            add(section(null, data.optionalText("title")?.takeIf { it != title }.orEmpty()))
                            add(CardSection("可能合适的地方", trialRows(data["why"])))
                            add(CardSection("还要确认的", trialRows(data["unknown"])))
                        }
                        data.optionalText("next_step")?.let { add(section("下一步", it)) }
                    }.filter { it.values.isNotEmpty() }
                    CardDto(id, title, sections, trialPlain = plain, trialFitLabel = if (v2) trialFitLabel(fitStatus, matchLabel) else null,
                        trialVisual = (data["visual"] as? JsonObject)?.let { runCatching { trialVisual(it) }.getOrNull() })
                }
                "receipt" -> {
                    val ids = (data["booking_ids"] as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonPrimitive)?.takeIf { it.isString }?.content }
                        .toSet() + listOfNotNull(data.optionalText("booking_id"))
                    val items = (data["items"] as? JsonArray).orEmpty().mapNotNull { row ->
                        val item = row as? JsonObject ?: return@mapNotNull null
                        val label = item.optionalText("label") ?: return@mapNotNull null
                        section(label, listOfNotNull(item.optionalText("date"), item.optionalText("time")).joinToString(" "),
                            item.optionalText("place").orEmpty())
                    }
                    CardDto(id, if (ids.isEmpty()) title else "约好了", (items.ifEmpty {
                        listOf(section(null, data.text("what").takeIf { ids.isEmpty() && it != title }.orEmpty()),
                            section("时间与地点", data.text("when"), data.text("where")))
                    }) + CardSection("提醒", data.strings("reminders").filter(String::isNotBlank).distinct()),
                        bookingReceiptIds = ids)
                }
                "lab.diff" -> {
                    val rows = data.objects("items").take(40).mapNotNull { runCatching { labRow(it) }.getOrNull() }
                    require(rows.isNotEmpty())
                    val panel = LabPanel(data.optionalText("source_label"), data.optionalText("date"), rows)
                    contents(section(null, data.optionalText("panel")?.takeIf { it != title }.orEmpty())).copy(lab = panel)
                }
                else -> contents(section(null, "这张卡片打不开。"))
            }
        }

        /** Optional drawing facts; a malformed part is left out, never the whole card. */
        private fun newsFacts(data: JsonObject): NewsFacts? {
            val figures = (data["figures"] as? JsonArray).orEmpty().take(3).mapNotNull { row ->
                runCatching {
                    val fig = row as JsonObject
                    val values = fig.objects("values").take(2)
                    NewsFigure(fig.text("label"), fig.optionalText("unit").orEmpty(),
                        values.map { it.optionalText("name").orEmpty() to it.number("value") },
                        values.map { it.optionalText("text") ?: it.number("value").display() })
                }.getOrNull()?.takeIf { it.values.isNotEmpty() }
            }
            val n = (data["n"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
                ?.takeIf { it > 0 && it == Math.floor(it) && it < 10_000_000 }?.toInt()
            val facts = NewsFacts(data.optionalText("kind"), data.optionalText("design"), n, figures)
            return facts.takeIf { it.kind != null || it.design != null || it.n != null || it.figures.isNotEmpty() }
        }

        private fun trialVisual(visual: JsonObject): TrialVisual {
            val counts = visual["counts"] as? JsonObject
            fun count(key: String) = (counts?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.toInt()?.coerceIn(0, 999) ?: 0
            val chips = (visual["chips"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }
                .filter(String::isNotBlank).take(4)
            val city = visual.optionalText("lead_city")
            val sites = (visual["site_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.toInt() ?: 0
            val place = city?.let { if (sites > 1) "${it}等 $sites 个中心" else it }
            val missing = (visual["missing"] as? JsonArray).orEmpty().mapNotNull { row ->
                when (row) {
                    is JsonPrimitive -> row.takeIf { it.isString }?.content
                    is JsonObject -> row.optionalText("question") ?: row.optionalText("label") ?: row.optionalText("text") ?: row.optionalText("needs")
                    else -> null
                }?.trim()?.takeIf(String::isNotBlank)
            }.distinct().take(4)
            val checked = (visual["checked"] as? JsonPrimitive)?.booleanOrNull == true
            return TrialVisual(chips, place, count("pass"), count("unknown"), count("blocks"), checked, missing)
        }

        /** A malformed history point is left out; a row without a name or value is left out by the caller. */
        private fun labRow(item: JsonObject): LabRow {
            val unit = item.optionalText("unit").orEmpty()
            val raw = item["value"] as? JsonPrimitive ?: invalid()
            val value = raw.takeUnless { it == JsonNull }?.content?.trim()?.takeIf(String::isNotBlank) ?: invalid()
            val flag = item.optionalText("flag")?.takeIf { it == "↑" || it == "↓" }.orEmpty()
            fun reading(element: JsonElement?) = (element as? JsonPrimitive)?.takeUnless { it == JsonNull }?.content?.trim()
                ?.takeIf(String::isNotBlank)
            val lastValue = reading(item["last"])
            val lastDate = item.optionalText("last_date")?.take(10)
            val history = (item["history"] as? JsonArray).orEmpty().take(12).mapNotNull { point ->
                val row = point as? JsonObject ?: return@mapNotNull null
                val day = row.optionalText("date")?.take(10) ?: return@mapNotNull null
                val number = (row["value"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
                    ?: return@mapNotNull null
                day to number
            }.sortedBy { it.first }.ifEmpty {
                listOfNotNull(lastValue?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { (lastDate ?: "") to it })
            }
            val last = lastValue?.let { text ->
                listOf(text, unit).filter(String::isNotBlank).joinToString(" ") + (lastDate?.let { "（$it）" } ?: "")
            }
            return LabRow(item.text("name").trim(), value, unit, item.optionalText("reference") ?: item.optionalText("ref_range"),
                flag, history, value.toDoubleOrNull()?.takeIf { it.isFinite() }, last)
        }

        private fun trialFitLabel(status: String?, label: String?): String = when (status) {
            "possible" -> "可能符合"
            "ineligible" -> "不符合"
            "unknown" -> "还说不准"
            else -> label?.takeIf { it in setOf("可能符合", "不符合", "还说不准") } ?: "还说不准"
        }

        private fun trialRows(value: JsonElement?, vararg titleKeys: String): List<String> =
            (value as? JsonArray).orEmpty().take(512).mapNotNull { row ->
                when (row) {
                    is JsonObject -> listOfNotNull(titleKeys.firstNotNullOfOrNull(row::optionalText), row.optionalText("reason"))
                        .distinct().joinToString("：").takeIf(String::isNotBlank)
                    is JsonPrimitive -> row.takeIf { it.isString }?.content?.trim()?.takeIf(String::isNotBlank)
                    else -> null
                }
            }

        private fun recovery(data: JsonObject): RecoveryCard {
            val weeks = data.numbers("weeks")
            require(weeks.isNotEmpty() && weeks.zipWithNext().all { (a, b) -> a < b })
            fun band(values: JsonObject, label: String): RecoveryBand {
                val low = values.numbers("p10")
                val median = values.numbers("p50")
                val high = values.numbers("p90")
                require(listOf(low, median, high).all { it.size == weeks.size })
                require(weeks.indices.all { low[it] <= median[it] && median[it] <= high[it] })
                return RecoveryBand(label, median, low, high)
            }
            fun point(value: JsonObject) = RecoveryPoint(value.number("week"), value.number("pads"))
            val history = if ("history" in data) data.objects("history").map(::point) else emptyList()
            require(history.zipWithNext().all { (a, b) -> a.week < b.week })
            return RecoveryCard(weeks, band(data.obj("current"), "照现在这样练"),
                data["scenario"]?.let { val scenario = it as? JsonObject ?: invalid(); band(scenario, scenario.text("label")) },
                data["goal_line"]?.let(::number), data["start"]?.let { point(it as? JsonObject ?: invalid()) }, history)
        }
    }
}

private fun section(label: String?, vararg values: String) = CardSection(label, values.filter(String::isNotBlank))
private fun JsonObject.optionalText(key: String) = (get(key) as? JsonPrimitive)
    ?.takeIf { it.isString }?.content?.trim()?.takeIf(String::isNotBlank)
private fun JsonObject.text(key: String, empty: Boolean = false) = (get(key) as? JsonPrimitive)
    ?.takeIf { it.isString && (empty || it.content.isNotBlank()) }?.content ?: invalid()
private fun JsonObject.obj(key: String) = get(key) as? JsonObject ?: invalid()
private fun JsonObject.array(key: String) = (get(key) as? JsonArray)?.also { require(it.size <= 512) } ?: invalid()
private fun JsonObject.objects(key: String) = array(key).map { (it as? JsonObject) ?: invalid() }
private fun JsonObject.strings(key: String) = array(key).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: invalid() }
private fun JsonObject.numbers(key: String) = array(key).map(::number)
private fun JsonObject.number(key: String) = number(get(key) ?: invalid())
private fun number(value: JsonElement) = (value as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
    ?.takeIf { it.isFinite() && it >= 0 && it <= 1_000_000 } ?: invalid()
private fun Double.display() = java.math.BigDecimal.valueOf(this).stripTrailingZeros().toPlainString()
private fun invalid(): Nothing = throw IllegalArgumentException("Invalid card field")

private fun safeLink(raw: String) = runCatching { URI(raw) }.getOrNull()
    ?.takeIf { it.scheme in setOf("https", "http") && it.host != null && it.userInfo == null }?.toASCIIString()
