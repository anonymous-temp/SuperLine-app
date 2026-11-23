package com.superline.app.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.ui.MarkdownModel
import com.wangzan101.mika.ui.MarkdownText

internal fun copyCardReply(parts: List<ReplyPart>, results: Map<String, CardLoad>,
    bookingStates: Map<String, com.superline.app.confirm.BookingStatus> = emptyMap(),
    hidden: Set<String> = emptySet(),
) =
    parts.map { part ->
        when (part) {
            is CardMarkdown -> MarkdownModel.toPlainText(part.text)
            is CardRef -> if (part.id in hidden) "" else (results[part.id] as? CardLoad.Available)?.card?.let { card ->
                card.copy(title = bookingCardTitle(card, card.bookingProposalId?.let(bookingStates::get))).plainText()
            } ?: "这张卡没打开"
        }
    }.filter(String::isNotBlank).joinToString("\n\n")

@Composable
internal fun CardReply(parts: List<ReplyPart>, repository: CardRepository, style: TextStyle,
    bubble: Modifier, results: MutableMap<String, CardLoad>,
    bookingStates: Map<String, com.superline.app.confirm.BookingStatus>,
    bookingMatches: List<BookingCardMatch>,
    olderCards: List<String>,
    hidden: MutableMap<String, Unit>,
) {
    Column( verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parts.forEachIndexed { index, part ->
            key(index, part) {
                when (part) {
                    is CardMarkdown -> if (part.text.isNotBlank()) MarkdownText(part.text, style, bubble)
                    is CardRef -> {
                        var retry by remember(repository, part.id) { mutableIntStateOf(0) }
                        val result = results[part.id] ?: CardLoad.Loading
                        LaunchedEffect(repository, part.id, retry) {
                            if (result !is CardLoad.Available && (retry != 0 || result == CardLoad.Loading)) {
                                results[part.id] = CardLoad.Loading
                                results[part.id] = repository.get(part.id)
                            }
                        }
                        val card = (result as? CardLoad.Available)?.card
                        val proposal = card?.bookingProposalId
                        val duplicateOf = card?.let { matchedBookingProposal(it, bookingMatches) }
                        LaunchedEffect(repository, duplicateOf, olderCards) {
                            if (duplicateOf != null && repository.hasBookingProposal(duplicateOf, olderCards)) {
                                hidden[part.id] = Unit
                            } else hidden.remove(part.id)
                        }
                        LaunchedEffect(repository, proposal) {
                            if (proposal != null) repository.refreshBookingStatus(proposal)
                        }
                        if (part.id !in hidden) SuperlineCardContent(result, proposal?.let(bookingStates::get)) { retry++ }
                    }
                }
            }
        }
    }
}
