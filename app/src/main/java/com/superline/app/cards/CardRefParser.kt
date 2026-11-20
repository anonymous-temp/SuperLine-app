package com.superline.app.cards

import com.superline.core.cards.CardMarkers
import com.superline.core.cards.CardReference

internal sealed interface ReplyPart
internal data class CardRef(val id: String) : ReplyPart
internal data class CardMarkdown(val text: String) : ReplyPart

internal object CardRefParser {
    fun parse(text: String, attachments: List<String> = emptyList()): List<ReplyPart> = buildList {
        CardMarkers.strip(text).takeIf(String::isNotBlank)?.let { add(CardMarkdown(it)) }
        attachments.distinct().filter(CardReference::valid).forEach { add(CardRef(it)) }
    }
}
