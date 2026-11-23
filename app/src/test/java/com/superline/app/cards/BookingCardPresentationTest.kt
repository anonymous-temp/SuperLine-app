package com.superline.app.cards

import com.superline.app.confirm.BookingStatus
import com.superline.core.cards.CardDto
import com.superline.core.cards.CardSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookingCardPresentationTest {
    private fun proposal(vararg labels: String) = CardDto("card_a1b2c3d4e5f6", "请确认预约",
        labels.map { CardSection(it, listOf("11 月 24 日 09:00")) } + CardSection("提醒", listOf("空腹")), bookingProposalId = "prop_abc")

    @Test fun oneBookingOneCardWhoseTitleFollowsTheSingleTrueStatus() {
        val card = proposal("检验抽血")
        assertEquals("约抽血 · 等你点同意", bookingCardTitle(card, BookingStatus.Pending))
        assertEquals("约好了 · 抽血", bookingCardTitle(card, BookingStatus.Submitted))
        assertEquals("预约已取消 · 抽血", bookingCardTitle(card, BookingStatus.Cancelled))
    }

    @Test fun anUnknownStatusIsNeverPresentedAsPendingOrDone() {
        assertEquals("预约 · 看不到现在的状态", bookingCardTitle(proposal("检验抽血"), null))
    }

    @Test fun severalItemsAreJoinedAndRemindersAreNotItems() {
        assertEquals("约打针、复查 · 等你点同意", bookingCardTitle(proposal("打针", "复查"), BookingStatus.Pending))
    }

    @Test fun nonBookingCardsKeepTheirTitle() {
        val card = CardDto("card_a1b2c3d4e5f6", "最近的新进展", emptyList())
        assertEquals("最近的新进展", bookingCardTitle(card, BookingStatus.Submitted))
        assertNull(card.bookingProposalId)
    }

    @Test fun aReceiptMatchesItsProposalOnlyByRecordedBookingIds() {
        val receipt = CardDto("card_b1b2c3d4e5f6", "约好了", emptyList(), bookingReceiptIds = setOf("book_1", "book_2"))
        val matches = listOf(BookingCardMatch("prop_other", setOf("book_9")), BookingCardMatch("prop_abc", setOf("book_1", "book_2", "book_3")))
        assertEquals("prop_abc", matchedBookingProposal(receipt, matches))
        assertNull(matchedBookingProposal(receipt.copy(bookingReceiptIds = emptySet()), matches))
        assertNull(matchedBookingProposal(receipt, listOf(BookingCardMatch("prop_other", setOf("book_9")))))
    }
}
