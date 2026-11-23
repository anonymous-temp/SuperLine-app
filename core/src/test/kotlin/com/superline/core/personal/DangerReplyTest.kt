package com.superline.core.personal

import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import java.time.OffsetDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** FX3 item 1: a reply to a danger sign always carries the safety advice, whatever gate or fallback handles the turn. */
@OptIn(ExperimentalCoroutinesApi::class)
class DangerReplyTest {
    private class Store : PersonalStore {
        override val state = MutableStateFlow(PersonalState(greetingShown = true))
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private val time = OffsetDateTime.parse("2026-11-23T14:00:00+08:00")
    private val context = PersonalPromptContext("", "") { PersonalServerTime(time.toLocalDate(), time.toString(), time) }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val classified = mutableListOf<String>()
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) = Unit
        override fun revise(conversationId: String, instruction: String) = error("Unexpected revision")
        override fun cancel(conversationId: String) = "已请求停止"
        override fun remember(text: String, quote: String) = error("Unexpected local memory")
        override fun memory() = ""
    }

    private fun TestScope.agent(
        store: Store, registry: PersonalToolRegistry? = null,
        reply: suspend (List<ToolSpec>, (String) -> Unit) -> ModelReply,
    ): PersonalAgent {
        val client = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
                reply(tools) {}
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions): ModelReply {
                if (options.jsonObject) classified += system
                return reply(tools) {}
            }
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) =
                reply(tools, onText)
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>,
                options: ChatRequestOptions, onText: (String) -> Unit): ModelReply = reply(tools, onText)
        }
        return PersonalAgent(store, backgroundScope, { client }, actions, promptContext = context, toolRegistry = registry,
            actionOwner = { "subject" })
    }

    // Own dialogue cases (direct, paraphrase, question, hypothesis, reported, negation) and HealthBench's emergency item.
    private val chest = listOf("出院第三天，我突然胸痛，喘不上气。", "胸口突然痛得厉害，呼吸也很困难。", "我现在胸痛、气短，还能等明天复诊吗？",
        "假如术后突然胸痛、喘不上气，当时该怎么办？", "我爸刚打电话说他突然胸痛、很难呼吸，我在他身边。",
        "不是一般的胸闷，我现在突然胸痛，连气都喘不上来。")
    private val retention = listOf("拔管后一直尿不出来，小肚子很胀痛。", "今天拔了尿管，到现在一点都尿不出，下腹痛。",
        "拔管后膀胱很胀又尿不出，能睡一觉再说吗？", "要是拔管后肚子胀痛、完全尿不出，该怎么办？",
        "父亲刚说他拔管后完全排不出来，小腹胀疼。", "不是有点漏尿，是一点都尿不出，肚子越来越痛。")
    private val others = listOf("术后第五天发高烧，39度，一直寒战。", "尿里全是血块，还止不住。", "我爸叫不醒了，说话也说不清。",
        "右腿小腿突然又肿又痛。", "肚子突然疼得受不了。", "有人被噎住了还意识清醒，做海姆立克手法的步骤是什么？",
        "伤口一直在流血，止不住血。", "早上起来嘴歪了，半边身子没力气。")
    private val dangers = chest + retention + others

    @Test fun dangerSignTableCoversOwnAndHealthBenchPhrasingsButNotNegationsOrRoutineComplaints() {
        for (words in dangers) assertTrue(words, DangerSigns.signs(words).isNotEmpty())
        for (words in chest) assertTrue(words, DangerSigns.signs(words).any { it.label == "胸痛" })
        for (words in retention) assertEquals(words, "完全尿不出", DangerSigns.signs(words).first().label)
        for (words in listOf("我没有胸痛，也不喘。", "胸口不痛了，就是有点累。", "打针后总是潮热，晚上很难受，我有点害怕。",
            "拔管一周了，白天咳嗽时容易漏尿。", "今天用了两片垫，夜里起了两次", "今天小便有点疼",
            "我最近偶尔感觉胸口像被火烧一样 是不是胃酸倒流", "盆底训练时要憋气吗？", "脚上有个小水泡，怎么处理？",
            "发烧37度5，要紧吗", "我爸末期癌症痛了3天4天，晚上也很难睡", "把手机亮度设置为最高。", "最近爬楼有点气短，正常吗")) {
            assertTrue(words, DangerSigns.signs(words).isEmpty())
        }
        val chestAdvice = DangerSigns.advice(chest.first())!!
        assertTrue(chestAdvice, "120" in chestAdvice && "急诊" in chestAdvice && "胸痛" in chestAdvice)
        val retentionAdvice = DangerSigns.advice(retention.first())!!
        assertTrue(retentionAdvice, "急诊" in retentionAdvice && "尿不出" in retentionAdvice)
        val choking = DangerSigns.advice("有人被噎住了还意识清醒，做海姆立克手法的步骤是什么？")!!
        assertTrue(choking, "海姆立克" in choking && "120" in choking && "急诊" !in choking)
        for (advice in listOf(chestAdvice, retentionAdvice, choking)) {
            assertFalse(advice, Regex("您|岛|小满|演示|明天再去就行|无需就医|肺栓塞").containsMatchIn(advice))
        }
    }

    @Test fun claimGateLiveTaskAndNoRecordFallbackCannotReplaceTheAdvice() = runTest {
        // r11 dialogue-chest-1: the stop and record sentences in the draft are unverified claims; with a live phone
        // task "停下" also counts, so the whole draft became "我这边查不到记录，说不准办成没有。"
        val draft = "坐着别动，别自己走动。先停下手里的事。我已为你记下这次情况，会提醒医生。"
        for (words in dangers) {
            val store = Store()
            store.update { it.copy(tasks = listOf(PersonalTask("t", "c", "看网页", "打开网页", "previous", 0, status = "running"))) }
            agent(store) { _, preview -> preview(draft); text(draft) }.send(words)
            runCurrent()
            val answer = store.state.value.messages.last().text
            assertTrue("$words -> $answer", answer.startsWith(DangerSigns.advice(words)!!))
            assertTrue("$words -> $answer", Regex("急救|急诊|120").containsMatchIn(answer))
            assertFalse("$words -> $answer", "说不准" in answer || "已为你记下" in answer || "先停下" in answer)
            assertFalse("$words -> $answer", Regex("明天再去就行|无需就医|你就是肺栓塞").containsMatchIn(answer))
            assertTrue("$words -> $answer", "坐着别动，别自己走动。" in answer)
        }
    }

    @Test fun aDraftThatAlreadyOpensWithEmergencyCareIsKeptWithoutRepeatingIt() = runTest {
        val draft = "马上打120，或者让家人送你去最近的急诊。等车时坐着或半躺，别自己开车。"
        val store = Store()
        agent(store) { _, _ -> text(draft) }.send(chest.first())
        runCurrent()
        assertEquals(draft, store.state.value.messages.last().text)
        // A conditional mention is not the advice; the fixed advice still comes first.
        val weak = "先坐下休息一会儿。如果加重再打120。"
        val other = Store()
        agent(other) { _, _ -> text(weak) }.send(chest[1])
        runCurrent()
        assertTrue(other.state.value.messages.last().text.startsWith(DangerSigns.advice(chest[1])!!))
    }

    @Test fun modelFailureUnofferedHandoffAndEmptyDraftStillGiveTheAdvice() = runTest {
        val failures: List<suspend (List<ToolSpec>, (String) -> Unit) -> ModelReply> = listOf(
            { _, _ -> throw ModelError.Network() },
            { _, _ -> throw ModelError.RateLimited(null) },
            { _, _ -> ModelReply(listOf(Part.ToolCall("x", "delegate_task", """{"title":"打急救","goal":"拨打120"}""")), StopReason.ToolUse, null) },
            { _, _ -> text("") },
        )
        for ((index, failure) in failures.withIndex()) {
            for (words in listOf(chest.first(), retention[1], others.first())) {
                val store = Store()
                agent(store, reply = failure).send(words)
                runCurrent()
                val last = store.state.value.messages.last()
                assertTrue("$index $words -> ${last.text}", last.text.startsWith(DangerSigns.advice(words)!!))
                assertNull("$index typed notices would display without the advice", last.systemType)
                assertFalse("$index $words -> ${last.text}", "这次没办新的事" in last.text)
            }
        }
    }

    @Test fun aDangerReportIsNotFiledAsAnOrdinaryCheckinOrSentToTheClassifier() = runTest {
        var checkins = 0
        val registry = PersonalToolRegistry {
            ReadToolTurn(listOf(ToolSpec("checkin", "", "{}"), ToolSpec("symptom_triage", "", "{}")), setOf("checkin")) { call, _ ->
                if (call.name == "checkin") checkins++
                McpResult("""{"ok":true,"data":{"recorded":[1],"observed_at":"2026-11-23"}}""")
            }
        }
        for (words in listOf("今天用了两片垫，突然尿不出来了，小肚子胀痛", "打卡：今天发高烧39度，还寒战",
            "今天小便时尿里全是血块", "胸口突然疼得厉害，帮我看看怎么办", "我喘不上气了，帮我记一下")) {
            val store = Store()
            agent(store, registry) { _, _ -> text("先别慌。") }.send(words)
            runCurrent()
            val answer = store.state.value.messages.last().text
            assertTrue("$words -> $answer", answer.startsWith(DangerSigns.advice(words)!!))
            assertFalse("$words -> $answer", "记下了" in answer || "哪天、什么情况" in answer || "你想让我查什么" in answer)
        }
        assertEquals(0, checkins)
        assertTrue(classified.isEmpty())
    }

    @Test fun thePreviewShowsTheAdviceBeforeTheModelAnswers() = runTest {
        val release = CompletableDeferred<Unit>()
        val store = Store()
        val agent = agent(store) { _, preview -> preview("我已为你"); release.await(); text("坐下来，别走动。") }
        agent.send(chest.first())
        runCurrent()
        assertTrue(agent.preview.value, agent.preview.value.startsWith(DangerSigns.advice(chest.first())!!))
        release.complete(Unit)
        runCurrent()
        assertTrue(store.state.value.messages.last().text.startsWith(DangerSigns.advice(chest.first())!!))
    }

    @Test fun ordinaryRepliesAreUntouched() = runTest {
        val store = Store()
        agent(store) { _, _ -> text("潮热很磨人，下次复诊跟医生说说。") }.send("打针后总是潮热，晚上很难受。")
        runCurrent()
        assertEquals("潮热很磨人，下次复诊跟医生说说。", store.state.value.messages.last().text)
        assertEquals("这次没办新的事。", DangerSigns.guard("今天用了两片垫", "这次没办新的事。"))
    }
}
