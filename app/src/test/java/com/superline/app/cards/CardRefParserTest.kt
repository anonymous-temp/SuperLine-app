package com.superline.app.cards

import org.junit.Assert.assertEquals
import org.junit.Test

class CardRefParserTest {
    private val id = "card_a1b2c3d4e5f6"
    private val inline = "```superline-card $id```"

    @Test fun acceptsClosedStandaloneContractFormsAndKeepsMarkdown() {
        val message = "先看图\r\n$inline\r\n\r\n| A |\n|---|\n| B |\n\n" +
            "```superline-card\n$id\n```\n\n```superline-card $id\n```"
        val parts = CardRefParser.parse(message)
        assertEquals(listOf(id, id, id), parts.filterIsInstance<CardRef>().map { it.id })
        assertEquals("先看图\r\n", (parts.first() as CardMarkdown).text)
        assertEquals("\r\n| A |\n|---|\n| B |\n\n", (parts[2] as CardMarkdown).text)
    }

    @Test fun acceptsTheWholeMarkerInsideABareFence() {
        // What the model wrote on the lab for the forecast card.
        val parts = CardRefParser.parse("差别主要在中后段。\n```\nsuperline-card $id\n```\n您今天还没打卡呢。")
        assertEquals(listOf(CardMarkdown("差别主要在中后段。\n"), CardRef(id), CardMarkdown("您今天还没打卡呢。")), parts)
        for (text in listOf("```\nsuperline-card card_bad\n```", "```text\nsuperline-card $id\n```",
            "```\nsuperline-card $id\nmore\n```", "> ```\n> superline-card $id\n> ```")) {
            assertEquals(text, listOf(CardMarkdown(text)), CardRefParser.parse(text))
        }
    }

    @Test fun ignoresNestedQuotedIndentedInvalidAndIncompleteReferences() {
        val cases = listOf(
            "````text\n$inline\n````", "> $inline", "- $inline", "    $inline",
            "消息 $inline", "```superline-card\n$id", "```superline-card $id",
            "```superline-card card_bad```", "<pre>\n$inline\n</pre>",
            "```superline-card\n$id\n``` tail",
        )
        for (text in cases) assertEquals(text, listOf(CardMarkdown(text)), CardRefParser.parse(text))
    }
}
