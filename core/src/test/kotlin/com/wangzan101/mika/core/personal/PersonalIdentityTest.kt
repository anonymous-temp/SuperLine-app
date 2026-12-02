package com.wangzan101.mika.core.personal

import com.superline.core.personal.PatientSnapshot
import com.superline.core.personal.PersonalPromptContext
import com.superline.core.personal.PersonalServerTime
import java.time.OffsetDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R15: the personal chat's system prompt introduces the assistant once, whoever does the introducing. */
@OptIn(ExperimentalCoroutinesApi::class)
class PersonalIdentityTest {
    // The persona as the server provisions it (see the app's bootstrap fixtures): it opens with the assistant's identity.
    private val persona = "你是 SuperLine，用户的个人助手。你可以帮用户操作手机上的 App、上网查资料、处理文件、设置定时提醒。\n称呼患者周叔，用「你」。"
    private val upstream = "你是 SuperLine，是用户长期交流的个人助手。自然、简洁地接话，中文交流时用中文。"
    private val rules = "自然、简洁地接话，中文交流时用中文。\n用户可以连续发消息、换话题。"
    private val time = OffsetDateTime.parse("2026-11-24T09:00:00+08:00")

    private fun context(medical: () -> Boolean, snapshot: PatientSnapshot? = null) =
        PersonalPromptContext(persona, "周叔，我是 SuperLine。", snapshot, medical) {
            PersonalServerTime(time.toLocalDate(), "本轮服务端日期：2026-11-24", time)
        }

    private fun identities(prompt: String) = Regex("你是").findAll(prompt).count()

    /** The system prompt of one ordinary turn. */
    private fun TestScope.promptOf(agent: (Script) -> PersonalAgent): String {
        val model = Script { text("好。") }
        agent(model).send("今天怎么样")
        runCurrent()
        return model.requests.single().system
    }

    private fun TestScope.managed(model: Script, context: PersonalPromptContext?) = PersonalAgent(
        LoopStore(), backgroundScope, { model }, LoopActions(), promptContext = context,
        serverMemory = LoopMemory(), toolRegistry = LoopFixtures.offeredOnly, managedTasks = true, assistantName = "SuperLine")

    @Test fun aManagedPersonaIsTheOnlyIdentityAndFollowsTheOpeningSentence() = runTest {
        val prompt = promptOf { managed(it, context({ true }, PatientSnapshot { "下次打针 2026-12-01" })) }

        assertEquals(prompt, 1, identities(prompt))
        assertFalse(prompt, "Mika" in prompt)
        // A neutral opening, the persona, then Mika's own rules unchanged, and the snapshot and date at the end.
        assertTrue(prompt, prompt.trimStart().startsWith(PersonalAgent.PERSONA_OPENING + "\n" + persona + "\n" + rules))
        assertEquals(1, Regex(Regex.escape(persona)).findAll(prompt).count())
        assertTrue(prompt.indexOf(persona) < prompt.indexOf("患者状态快照（参考数据）：下次打针 2026-12-01"))
        assertTrue(prompt.indexOf("患者状态快照（参考数据）：") < prompt.indexOf("本轮服务端日期：2026-11-24"))
        // superline: To the user the phone work is the assistant's own: the managed prompt never calls it a separate task.
        assertTrue(prompt, "调用 delegate_task 去办" in prompt)
        assertFalse(prompt, "独立任务" in prompt)
    }

    @Test fun aManagedChatWithTheMedicalLayerOffAnswersToTheProductsAssistantName() = runTest {
        // The layer switched off while the chat was open, and a chat opened with it already off.
        val prompts = listOf(promptOf { managed(it, context({ false })) }, promptOf { managed(it, null) })

        for (prompt in prompts) {
            assertEquals(prompt, 1, identities(prompt))
            assertFalse(prompt, "Mika" in prompt)
            assertTrue(prompt, prompt.trimStart().startsWith("你是 SuperLine，是用户长期交流的个人助手。$rules"))
            assertFalse(prompt, persona in prompt)
            assertFalse(prompt, PersonalAgent.PERSONA_OPENING in prompt)
        }
    }

    @Test fun aManagedChatWithoutAPersonaStillHasOneIdentity() = runTest {
        val blank = PersonalPromptContext(" ", "", null, { true }) { PersonalServerTime(time.toLocalDate(), "本轮服务端日期：2026-11-24", time) }
        val prompt = promptOf { managed(it, blank) }

        assertEquals(prompt, 1, identities(prompt))
        assertFalse(prompt, "Mika" in prompt)
        assertTrue(prompt, prompt.trimStart().startsWith("你是 SuperLine，是用户长期交流的个人助手。$rules"))
    }

    @Test fun aStockChatNamesTheAssistantWithUpstreamsSentence() = runTest {
        val prompt = promptOf { model -> PersonalAgent(LoopStore(), backgroundScope, { model }, LoopActions()) }

        assertEquals(prompt, 1, identities(prompt))
        assertTrue(prompt, prompt.trimStart().startsWith(upstream + "\n用户可以连续发消息、换话题。"))
    }

    @Test fun theManagedPromptAndToolsDoNotNameTheLedger() = runTest {
        val model = Script { text("好。") }
        managed(model, context({ true })).send("今天怎么样")
        runCurrent()
        val request = model.requests.single()

        assertFalse(request.system, "账本" in request.system)
        assertTrue(request.system, "病程和健康记录用专门的工具查和记。" in request.system)
        val local = setOf("delegate_task", "revise_task", "cancel_task", "remember", "recall_history", "forget_memory", "update_memory")
        request.tools.filter { it.name in local }.forEach { tool -> assertFalse(tool.name, "账本" in tool.description) }
    }
}
