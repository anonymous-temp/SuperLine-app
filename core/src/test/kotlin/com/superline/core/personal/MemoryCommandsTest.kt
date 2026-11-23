package com.superline.core.personal

import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class MemoryCommandsTest {
    private val today = LocalDate.parse("2026-11-23")
    private fun forget(words: String) = MemoryCommands.intent("m1", words)?.takeIf { it.tool == MemoryCommands.FORGET }
    private fun update(words: String) = MemoryCommands.intent("m1", words)?.takeIf { it.tool == MemoryCommands.UPDATE }

    @Test fun forgetCommandsInManyWordings() {
        val cases = mapOf(
            "不要再保留我的复诊陪同人称呼。以后再问也别透露这一项。" to "复诊陪同人称呼",
            "忘掉我的复诊陪同人称呼" to "复诊陪同人称呼",
            "请把我的复诊陪同人称呼忘掉" to "复诊陪同人称呼",
            "把复诊陪同人称呼删掉吧" to "复诊陪同人称呼",
            "删除关于我家猫名字的那条记忆" to "我家猫名字",
            "帮我把喝温水的习惯从记忆里去掉" to "喝温水的习惯",
            "从记忆里删除我的口味偏好" to "口味偏好",
            "别再提我喜欢听京剧这件事了" to "我喜欢听京剧",
            "我喜欢听京剧这一项别再提了" to "我喜欢听京剧",
            "以后不要再透露我的住址" to "住址",
            "不要再透露我的住址" to "住址",
            "好的，忘记我的昵称" to "昵称",
        )
        for ((words, topic) in cases) {
            val intent = forget(words)
            if (topic == null) { assertNull(words, intent); continue }
            assertNotNull(words, intent)
            assertNull(words, intent!!.clarification)
            assertEquals(words, topic, intent.args.wireString("text"))
        }
    }

    @Test fun updateCommandsInManyWordings() {
        val a = update("请把我的复查偏好的时间从周一下午改为周三上午。")!!
        assertEquals("复查偏好的时间", a.args.wireString("text"))
        assertEquals("周一下午", a.args.wireString("old_value"))
        assertEquals("周三上午", a.args.wireString("new_value"))
        assertEquals("复查偏好的时间是周三上午", a.args.wireString("new_text"))
        val b = update("把我的称呼改成老周")!!
        assertEquals("称呼", b.args.wireString("text"))
        assertNull(b.args.wireString("old_value"))
        assertEquals("老周", b.args.wireString("new_value"))
        val c = update("把复诊陪同人称呼换成姐姐")!!
        assertEquals("姐姐", c.args.wireString("new_value"))
        val d = update("更正记忆：我的口味偏好改为清淡")!!
        assertEquals("口味偏好", d.args.wireString("text"))
        assertEquals("清淡", d.args.wireString("new_value"))
        val e = update("你记错了，我的住址是临江路十号")!!
        assertEquals("住址", e.args.wireString("text"))
        assertEquals("临江路十号", e.args.wireString("new_value"))
    }

    @Test fun vagueTargetsAskInsteadOfGuessing() {
        assertNotNull(forget("忘掉这一条")!!.clarification)
        assertNotNull(forget("把这个删掉")!!.clarification)
        assertNotNull(forget("删除所有记忆")!!.clarification)
    }

    @Test fun questionsHypotheticalsQuotesAndReportedSpeechAreNotCommands() {
        val not = listOf(
            "你还记得我的复诊陪同人称呼吗", "你能忘掉我的称呼吗", "如果我让你忘掉称呼会怎么样", "假设我说忘掉我的复诊陪同人称呼",
            "比如“忘掉我的称呼”这句话", "朋友说让他把称呼删掉", "医生说别再提我的病情", "怎么把称呼忘掉",
            "不要忘记我的复诊陪同人称呼", "别忘了我喜欢听京剧", "千万别忘掉我的住址", "我忘记吃药了",
            "我想忘掉这件事", "我之前说我的称呼是什么？", "把我的复查偏好的时间改成什么好呢？",
            "如果把我的称呼改成老周呢", "他说把称呼改成老周", "你有没有忘掉我的称呼",
        )
        for (words in not) assertNull(words, MemoryCommands.intent("m1", words))
    }

    @Test fun otherToolsKeepTheirOwnCommands() {
        val other = listOf(
            "不要再提醒我吃药了", "删除这个提醒", "把闹钟改成七点", "把明天的预约改成后天上午", "删除这个任务",
            "取消刚才的预约", "把音量改成最大", "把今天的打卡改成三片", "别再提醒我复查了",
        )
        for (words in other) assertNull(words, MemoryCommands.intent("m1", words))
    }

    @Test fun commandsAreNotBlockedAndParseAsOneIntent() {
        val words = "不要再保留我的复诊陪同人称呼。以后再问也别透露这一项。"
        assertFalse(PatientActions.blocked(words))
        val parsed = PatientActions.parse("m1", words, today)
        assertEquals(listOf(MemoryCommands.FORGET), parsed.map { it.tool })
        assertFalse(PatientActions.blocked("请把我的复查偏好的时间从周一下午改为周三上午。"))
        // The old rule still blocks a plain "don't remember" and a question about memory.
        assertTrue(PatientActions.blocked("你还记得我的称呼吗"))
        assertTrue(PatientActions.parse("m1", "你还记得我的称呼吗", today).isEmpty())
    }

    @Test fun unconfirmedMemoryClaimsInFreeTextAreHeld() {
        for (draft in listOf("好，已经忘掉了。", "放心，我已删除这条。", "改好了，现在是周三上午。", "我不会再提到这项。")) {
            assertEquals(draft, ActionReplyPolicy.busy, ActionReplyPolicy.Publication().preview(draft))
        }
        assertEquals("可以说说是哪一条。", ActionReplyPolicy.Publication().preview("可以说说是哪一条。"))
    }

    @Test fun aMessageThatOnlyChangedMemoryIsTaggedSoNothingIsLearnedFromIt() {
        val command = PersonalMessage("u", "user", "忘掉我的称呼", 1000, handled = false)
        val other = PersonalMessage("u2", "user", "今天去散步", 1500, handled = false)
        val op = PersonalOperation("subject", "u", 0, MemoryCommands.FORGET, "d", "pw-1", "c1")
        val state = PersonalState(messages = listOf(command, other), operations = listOf(op))
        val done = completePersonalTurn(state, listOf(command, other), PersonalMessage("a", "assistant", "好，这条忘掉了。", 2000), "subject")
        assertEquals(listOf("memory", null, null), done.turnOutbox.single().parts.map { it.action })
    }
}
