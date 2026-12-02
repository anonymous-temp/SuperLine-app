package com.superline.app.cards

import com.superline.core.cards.CardDto
import com.superline.core.cards.RecoveryCard
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CardMappingTest {
    private val fixture = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/superline/cards.json")).readText()).jsonArray
    private val id = "card_a1b2c3d4e5f6"

    @Test fun readsPublishedNewsAndRecoveryFixtures() {
        val news = CardDto.decode("card_9f0e1d2c3b4a", fixture.first().jsonObject)
        assertEquals(5, news.sections.first().values.size)
        assertEquals("https://example.org/a", news.source?.url)
        assertFalse(news.plainText().contains("这不是治疗建议"))
        val chart = CardDto.decode(id, fixture.last().jsonObject)
        assertEquals(listOf(2.0, 1.8), chart.recovery?.current?.median)
        assertNull(chart.recovery?.scenario)
        assertFalse(chart.plainText().contains("估计"))
    }

    /** The server writes a news summary in as many sentences as it needs: one to eight open, more is refused. */
    @Test fun newsSummaryOfOneToEightSentencesOpens() {
        fun news(count: Int): JsonObject {
            val sentences = JsonArray((1..count).map { JsonPrimitive("第${it}句。") })
            return Json.parseToJsonElement("""{"card_id":"$id","type":"push.news","title":"新进展","created_at":"2026-11-20T08:30:00+08:00",
                "data":{"item_id":"n1","sentences":$sentences,"source":{"name":"期刊","date":"2026-11-18","url":"https://example.org/a"}}}""").jsonObject
        }
        assertEquals(listOf("第1句。"), CardDto.decode(id, news(1)).sections.single().values)
        assertEquals((1..5).map { "第${it}句。" }, CardDto.decode(id, news(5)).sections.single().values)
        assertEquals(8, CardDto.decode(id, news(CardDto.MAX_NEWS_SENTENCES)).sections.single().values.size)
        assertThrows(IllegalArgumentException::class.java) { CardDto.decode(id, news(9)) }
        assertThrows(IllegalArgumentException::class.java) { CardDto.decode(id, news(0)) }
    }

    @Test fun newsWithoutDisclaimerCarriesCheckedFiguresAndSkipsBrokenOnes() {
        val json = Json.parseToJsonElement("""{"card_id":"$id","type":"push.news","title":"电刺激","created_at":"2026-11-20T08:30:00+08:00",
            "data":{"item_id":"n1","sentences":["一","二","三"],"source":{"name":"期刊","date":"2026-11-18","url":"https://example.org/a"},
            "kind":"新发表","design":"回顾性","n":110,
            "figures":[{"label":"尿垫试验减少","unit":"%","values":[{"name":"加电刺激","value":78.4,"text":"78.4"},{"name":"不加","value":75.6,"text":"75.6"}]},
                       {"label":"坏的","values":[{"name":"x","value":"abc"}]}]}}""").jsonObject
        val card = CardDto.decode(id, json)
        assertEquals("新发表", card.news?.kind)
        assertEquals(listOf("回顾性", "110 人"), card.news?.chips)
        assertEquals(1, card.news?.figures?.size)
        assertTrue(card.plainText().contains("尿垫试验减少：加电刺激 78.4%，不加 75.6%"))
        assertFalse(card.plainText().contains("这不是治疗建议"))
    }

    @Test fun trialVisualCountsPlaceAndMissing() {
        val card = trial("""{"trial_id":"NCT1","plain":"研究。","fit_status":"unknown","match":{"label":"还说不准"},
            "visual":{"chips":["3期","随机对照"],"lead_city":"上海","site_count":23,"checked":true,
              "counts":{"pass":5,"unknown":2,"blocks":0},"missing":["最近一次 PSA","病理报告"]}}""")
        val v = checkNotNull(card.trialVisual)
        assertEquals("上海等 23 个中心", v.place)
        assertEquals(7, v.total)
        assertTrue(card.plainText().contains("符合 5 条 · 待确认 2 条 · 不符合 0 条"))
        assertTrue(card.plainText().contains("还缺：最近一次 PSA、病理报告"))
    }

    @Test fun validatesBothBandsAndNeverFillsInvalidPoints() {
        val base = fixture.last().jsonObject
        val data = base.getValue("data").jsonObject
        val scenario = JsonObject(data.getValue("current").jsonObject + ("label" to JsonPrimitive("每天三组")))
        val history = Json.parseToJsonElement("""[{"week":11,"pads":2.3}]""")
        val both = JsonObject(base + ("data" to JsonObject(data + ("scenario" to scenario) + ("history" to history))))
        val plotted = CardDto.decode(id, both)
        assertEquals("每天三组", plotted.recovery?.scenario?.label)
        assertTrue(plotted.plainText().contains("之前记的：第 11 周 2.3 片"))
        val bad = JsonObject(data + ("current" to JsonObject(scenario + ("p10" to JsonArray(listOf(JsonPrimitive(9)))))))
        assertThrows(IllegalArgumentException::class.java) { CardDto.decode(id, JsonObject(base + ("data" to bad))) }
    }

    @Test fun mapsBookingTrialReceiptAndUnavailableLabValuesAsPlainText() {
        val cases = listOf(
            Triple("confirm.booking", """{"proposal_id":"prop_abc","items":[{"service":"inject","label":"打针","date":"2026-11-22","time":"09:00","place":"注射室","prep":"带就诊卡"}],"total_on_site_min_est":45}""", "45 分钟"),
            Triple("confirm.trial", """{"trial_id":"SLT-0007","title":"随访研究","what_happens":"研究医生核对","duration_min_est":5}""", "研究医生核对"),
            Triple("push.trial", """{"trial_id":"SLT-0007","title":"随访研究","why":["已有资料符合"],"unknown":["需要复核"],"next_step":"询问研究医生"}""", "需要复核"),
            Triple("receipt", """{"what":"预约已提交","when":"2026-11-22 09:00","where":"临江医院","reminders":["空腹"],"booking_id":"book_123"}""", "空腹"),
            Triple("lab.diff", """{"panel":"随访检验","items":[{"name":"空腹血糖","value":6.2,"unit":"mmol/L","last":null,"baseline":5.5,"flag":"↑"}]}""", "空腹血糖：6.2 mmol/L 偏高；上次：还没有记录"),
            Triple("future.card", "{}", "这张卡片打不开"),
        )
        for ((type, data, expected) in cases) {
            val json = Json.parseToJsonElement("""{"card_id":"$id","type":"$type","title":"标题","created_at":"2026-11-20T08:30:00+08:00","data":$data}""").jsonObject
            val card = CardDto.decode(id, json)
            assertTrue(type, card.plainText().contains(expected))
            assertEquals(if (type == "confirm.booking") "prop_abc" else null, card.bookingProposalId)
        }
    }

    @Test fun rendersTrialV2AndSuppressesLegacySections() {
        val card = trial("""{"trial_id":"NCT04972669","plain":"研究盆底肌训练。\n还需核对病历。","fit_status":"ineligible",
            "match":{"label":"可能符合","blocks":[{"label":"排除标准","reason":"病历中已有这项记录"}]},
            "open_questions":["最近的用药清单"],"why":["旧版理由"],"unknown":["旧版问题"]}""")
        assertEquals("""
            标题
            研究盆底肌训练。 还需核对病历。
            不符合
            不符合的地方
            排除标准：病历中已有这项记录
            还需要补的资料
            最近的用药清单
        """.trimIndent(), card.plainText())
    }

    @Test fun usesMatchLabelAndOmitsEmptyTrialSectionsForBothVersions() {
        val v2 = trial("""{"trial_id":"SLT-0007","match":{"label":"可能符合","blocks":[]},
            "open_questions":[],"why":["旧版理由"],"unknown":["旧版问题"]}""")
        assertEquals("可能符合", v2.trialFitLabel)
        assertTrue(v2.sections.isEmpty())
        val legacy = trial("""{"trial_id":"SLT-0007","title":"标题","why":[],"unknown":[""],"next_step":"询问研究医生"}""")
        assertNull(legacy.trialFitLabel)
        assertEquals("标题\n下一步\n询问研究医生", legacy.plainText())
    }

    private fun trial(data: String) = CardDto.decode(id, Json.parseToJsonElement(
        """{"card_id":"$id","type":"push.trial","title":"标题","created_at":"2026-11-20T08:30:00+08:00","data":$data}""",
    ).jsonObject)

    @Test fun labReportDrawsFlagsHistoryAndSkipsBrokenRows() {
        val json = Json.parseToJsonElement("""{"card_id":"$id","type":"lab.diff","title":"术后复查","created_at":"2026-11-26T10:00:00+08:00",
            "data":{"panel":"术后复查","date":"2026-11-24","source_label":"临江医院","items":[
              {"name":"总前列腺特异抗原","value":"0.02","unit":"ng/mL","reference":"0.00–4.00","flag":"","last":0.03,"last_date":"2026-11-13",
               "history":[{"date":"2026-11-13","value":0.03},{"date":"2026-08-20","value":19.3},{"date":"bad"},{"date":"2026-10-04","value":0.09}]},
              {"name":"空腹血糖","value":"7.12","unit":"mmol/L","reference":"3.90–6.10","flag":"↑","last":6.24,"last_date":"2026-10-30"},
              {"name":"血红蛋白","value":"138","unit":"g/L","reference":"130–175","recorded":false},
              {"name":"","value":"1"},{"value":"2"}]}}""").jsonObject
        val card = CardDto.decode(id, json)
        val lab = card.lab!!
        assertEquals("临江医院", lab.source)
        assertEquals(listOf("总前列腺特异抗原", "空腹血糖", "血红蛋白"), lab.rows.map { it.name })
        assertEquals(listOf(19.3, 0.09, 0.03), lab.rows[0].history.map { it.second })
        assertEquals(0.02, lab.rows[0].current)
        assertEquals(listOf(6.24), lab.rows[1].history.map { it.second })
        assertEquals(1, lab.flagged)
        assertTrue(card.plainText().contains("空腹血糖：7.12 mmol/L 偏高（参考 3.90–6.10）；上次：6.24 mmol/L（2026-10-30）"))
        assertTrue(card.sections.all { it.values.isEmpty() })
    }
}
