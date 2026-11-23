package com.superline.app.bootstrap

import org.junit.Assert.assertEquals
import org.junit.Test

class PatientQuickActionsTest {
    private fun action(id: String) = QuickAction(id, "标签$id", "send", "文字$id")

    @Test fun shortcutsAreFixedInOrderAndLimitedToFourSoTheyFitOneLine() {
        val shown = patientQuickActions(listOf("news", "trials", "booking", "checkin", "lab_photo", "extra").map(::action))
        assertEquals(listOf("lab_photo", "checkin", "booking", "trials"), shown.map { it.id })
    }

    @Test fun theNewsShortcutIsNotInTheComposerRow() {
        assertEquals(emptyList<String>(), patientQuickActions(listOf(action("news"))).map { it.id })
    }
}
