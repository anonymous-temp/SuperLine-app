package com.superline.core.cards

import java.net.URI
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.*

data class CardSection(val label: String? = null, val values: List<String>)
data class CardSource(val name: String, val date: String, val url: String?)
data class RecoveryPoint(val week: Double, val pads: Double)
data class RecoveryBand(val label: String, val median: List<Double>, val low: List<Double>, val high: List<Double>)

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
    val trialId: String? = null,
    val bookingReceiptIds: Set<String> = emptySet(),
) {
    fun plainText() = buildList {
        add(title)
        recovery?.let { add("估计"); addAll(it.summary()) }
        trialPlain?.let(::add)
        trialFitLabel?.let(::add)
        sections.forEach { section ->
            section.label?.let(::add)
            addAll(section.values)
        }
        source?.let { add(listOfNotNull("出处：${it.name}", it.date, it.url).joinToString(" · ")) }
    }.joinToString("\n")

    companion object {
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
                        "大约要 ${data.number("duration_min_est").display()} 分钟")).copy(trialId = data.text("trial_id"))
                }
                "push.news" -> {
                    data.text("item_id")
                    val sentences = data.strings("sentences").also { require(it.size == 3) }
                    val origin = data.obj("source")
                    val source = CardSource(origin.text("name"), origin.text("date"), safeLink(origin.text("url")))
                    require(data.text("disclaimer") == "这不是治疗建议")
                    contents(CardSection(values = sentences), section(null, "这不是治疗建议"), source = source)
                }
                "push.trial" -> {
                    val trialId = data.text("trial_id")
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
                    CardDto(id, title, sections, trialId = trialId, trialPlain = plain, trialFitLabel = if (v2) trialFitLabel(fitStatus, matchLabel) else null)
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
                    val items = data.objects("items").map { item ->
                        val unit = item.text("unit", empty = true)
                        fun reading(key: String) = item[key].takeUnless { it == null || it == JsonNull }?.let {
                            val value = (it as? JsonPrimitive)?.content ?: invalid()
                            listOf(value, unit).filter(String::isNotBlank).joinToString(" ")
                        } ?: "还没有记录"
                        val flag = when (val direction = item.text("flag", empty = true)) {
                            "↑" -> "偏高"
                            "↓" -> "偏低"
                            "" -> null
                            else -> "$direction"
                        }
                        CardSection(item.text("name"), listOfNotNull("本次：${reading("value")}",
                            "上次：${reading("last")}", "你平时的水平：${reading("baseline")}", flag))
                    }
                    contents(*(listOf(section(null, data.text("panel").takeIf { it != title }.orEmpty())) + items).toTypedArray())
                }
                else -> contents(section(null, "这张卡片打不开。"))
            }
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
            require(data.text("note") == "估计")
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
