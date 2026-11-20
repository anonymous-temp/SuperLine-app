package com.superline.app.cards

import com.superline.core.cards.CardMarkers
import org.junit.Assert.*
import org.junit.Test

class CardRefParserTest {
    private val id = "card_a1b2c3d4e5f6"

    @Test fun onlyToolAttachmentsRenderAndPreserveOrder() {
        val second = "card_000000000001"
        val text = "结果。\n```superline-card card_999999999999```"
        assertEquals(listOf(CardMarkdown("结果。\n"), CardRef(id), CardRef(second)),
            CardRefParser.parse(text, listOf(id, "task_bad", second, id)))
    }

    @Test fun hidesMalformedAndIncompleteMarkersDuringStreaming() {
        for (marker in listOf("```superline-card $id```", "```\nsuperline-card task_bad\n```",
            "superline-card task_42", "```superline-future unknown_42```", "```superline-card\n$id\n```",
            "```superline-future {\"id\":\"unknown:42\"}\n```")) {
            assertTrue(CardRefParser.parse(marker).isEmpty())
            for (end in 1..marker.length) {
                val preview = CardMarkers.strip("结果。" + marker.take(end), streaming = true)
                assertEquals(marker.take(end), "结果。", preview.trimEnd())
            }
        }
        assertEquals(listOf(CardMarkdown("结果。")), CardRefParser.parse("结果。$id"))
        val ordinary = "**结果**\n\n```kotlin\nval value = 1\n```"
        assertEquals(listOf(CardMarkdown(ordinary)), CardRefParser.parse(ordinary))
    }
}
