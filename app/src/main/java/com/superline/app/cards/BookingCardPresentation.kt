package com.superline.app.cards

import com.superline.app.confirm.BookingStatus
import com.superline.core.cards.CardDto
import com.superline.core.mcp.parseObject
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.personal.PersonalMessage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun bookingCardTitle(card: CardDto, status: BookingStatus?): String {
    if (card.bookingProposalId == null) return card.title
    val labels = card.sections.takeWhile { it.label != null && it.label != "提醒" }.mapNotNull { it.label }
    val item = labels.joinToString("、") { if (it == "检验抽血") "抽血" else it }.ifBlank { "检查" }
    return when (status) {
        BookingStatus.Pending -> "约$item · 等你点同意"
        BookingStatus.Submitted -> "约好了 · $item"
        BookingStatus.Cancelled -> "预约已取消 · $item"
        null -> "预约 · 看不到现在的状态"
    }
}

internal data class BookingCardMatch(val proposal: String, val ids: Set<String>)

internal fun bookingCardMatches(messages: List<PersonalMessage>): List<BookingCardMatch> =
    messages.flatMap { message -> message.bookingReceipts }.mapNotNull { receipt ->
        val data = parseObject(receipt.result.content)?.get("data") as? JsonObject ?: return@mapNotNull null
        if (receipt.result.isError || data.wireString("status") != "submitted") return@mapNotNull null
        val proposal = data.wireString("proposal_id") ?: return@mapNotNull null
        val ids = (data["booking_ids"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content
        }.toSet()
        BookingCardMatch(proposal, ids).takeIf { ids.isNotEmpty() }
    }

internal fun matchedBookingProposal(card: CardDto, matches: List<BookingCardMatch>): String? =
    matches.firstOrNull { card.bookingReceiptIds.isNotEmpty() && it.ids.containsAll(card.bookingReceiptIds) }?.proposal
