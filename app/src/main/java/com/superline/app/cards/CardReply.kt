package com.superline.app.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.ui.MarkdownModel
import com.wangzan101.mika.ui.MarkdownText

internal fun copyCardReply(parts: List<ReplyPart>, results: Map<String, CardLoad>) =
    parts.map { part ->
        when (part) {
            is CardMarkdown -> MarkdownModel.toPlainText(part.text)
            is CardRef -> (results[part.id] as? CardLoad.Available)?.card?.plainText() ?: "卡片暂时打不开"
        }
    }.filter(String::isNotBlank).joinToString("\n\n")

@Composable
internal fun CardReply(parts: List<ReplyPart>, repository: CardRepository, style: TextStyle,
    bubble: Modifier, results: MutableMap<String, CardLoad>,
) {
    val bookingStates = repository.bookingStates?.collectAsState()?.value.orEmpty()
    Column(bubble, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parts.forEachIndexed { index, part ->
            key(index, part) {
                when (part) {
                    is CardMarkdown -> if (part.text.isNotBlank()) MarkdownText(part.text, style)
                    is CardRef -> {
                        var retry by remember(repository, part.id) { mutableIntStateOf(0) }
                        val result = results[part.id] ?: CardLoad.Loading
                        LaunchedEffect(repository, part.id, retry) {
                            if (result !is CardLoad.Available && (retry != 0 || result == CardLoad.Loading)) {
                                results[part.id] = CardLoad.Loading
                                results[part.id] = repository.get(part.id)
                            }
                        }
                        val proposal = (result as? CardLoad.Available)?.card?.bookingProposalId
                        LaunchedEffect(repository, proposal) {
                            if (proposal != null) repository.refreshBookingStatus(proposal)
                        }
                        SuperlineCardContent(result, proposal?.let(bookingStates::get)) { retry++ }
                    }
                }
            }
        }
    }
}
