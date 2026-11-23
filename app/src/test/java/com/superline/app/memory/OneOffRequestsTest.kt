package com.superline.app.memory

import com.superline.core.personal.PersonalOutboxTurn
import com.superline.core.personal.PersonalTurnPart
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneOffRequestsTest {
    private fun turn(vararg said: String) = PersonalOutboxTurn("owner", "r1",
        said.map { PersonalTurnPart("user", it, "2026-11-23T08:00:00Z") } + PersonalTurnPart("assistant", "好", "2026-11-23T08:00:01Z"))

    @Test fun alarmsRemindersBookingsAndPhoneChoresAreNotDistilled() {
        for (text in listOf("定明早6:50闹钟", "帮我订明天早上9:40的闹钟", "提醒我下午三点吃药", "帮我约周三抽血", "打开微信看看谁找过我")) {
            assertTrue(text, OneOffRequests.skipsExtraction(turn(text)))
        }
    }

    @Test fun durableWordingAndOrdinaryTalkStillGoToMemory() {
        for (text in listOf("以后抽血都约早上第一个号", "我每次都约上午", "我喜欢早上练盆底肌", "今天有点累", "记住我对青霉素过敏")) {
            assertFalse(text, OneOffRequests.skipsExtraction(turn(text)))
        }
    }

    @Test fun aMixedTurnIsStillDistilled() {
        assertFalse(OneOffRequests.skipsExtraction(turn("定明早6:50闹钟", "我最近睡得不好")))
    }

    @Test fun aTurnWithoutPatientSpeechIsNotSkippedByThisRule() {
        assertFalse(OneOffRequests.skipsExtraction(PersonalOutboxTurn("o", "r", emptyList())))
    }
}
