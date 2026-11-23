package com.superline.core.personal

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class Fx6aMemoryReplyTest {
    private fun remember(text: String) = ActionIntent("s", 0, "remember", JsonObject(mapOf("text" to JsonPrimitive(text))))
    private fun said(stage: String, text: String) = ActionReplyPolicy.sentence(remember(text), ActionReceipt(stage))

    @Test fun rememberingRepeatsTheContentInsteadOfPointingAtThePage() {
        for (stage in listOf("PendingSync", "Readable", "Accepted")) {
            assertEquals("记下了：以后复查约周一下午。", said(stage, "以后复查约周一下午"))
        }
        assertEquals("正在记：以后复查约周一下午。", said("Saving", "以后复查约周一下午。"))
        assertFalse(said("PendingSync", "我的复诊陪同人是我哥哥").contains("我的记忆"))
    }

    @Test fun aLongStatementIsShortenedAndAnEmptyOneStillAnswers() {
        assertEquals("记下了。", said("PendingSync", ""))
        assertEquals(true, said("Readable", "喜".repeat(80)).length < 60)
    }

    @Test fun oneUnsureCandidateIsAskedAboutNotListed() {
        val forget = ActionIntent("s", 0, MemoryCommands.FORGET)
        val one = ActionReplyPolicy.sentence(forget, ActionReceipt("memory_ambiguous", detail = "「以后复查都约周一下午」"))
        assertEquals("你说的是不是这条：「以后复查都约周一下午」？是的话告诉我，我就忘掉。", one)
        val two = ActionReplyPolicy.sentence(forget, ActionReceipt("memory_ambiguous", detail = "「甲」；「乙」"))
        assertEquals("有几条像：「甲」；「乙」。是哪一条？", two)
    }

    @Test fun forgettingNeverEchoesTheForgottenLine() {
        val forget = ActionIntent("s", 0, MemoryCommands.FORGET)
        assertEquals("好，这条忘掉了。", ActionReplyPolicy.sentence(forget, ActionReceipt("memory_forgotten", detail = "我的复诊陪同人是我哥哥")))
    }
}
