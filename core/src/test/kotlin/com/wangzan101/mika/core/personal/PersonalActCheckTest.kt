package com.wangzan101.mika.core.personal

import com.superline.core.mcp.ConfirmGrant
import com.wangzan101.mika.core.model.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * R14: after a reply that called no tool, one hidden step lets the model make the call its words announced. The
 * reply streams as the preview meanwhile; it is stored only if that step yields no action, and withdrawn otherwise.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PersonalActCheckTest {
    private fun LoopStore.assistant() = state.value.messages.filter { it.role == "assistant" }
    /** The request ends with the app's note: the act-check itself, forced or as the fallback. */
    private val LoopRequest.isCheck get() = messages.last().parts.singleOrNull() == Part.Text(PersonalAgent.ACT_CHECK)

    @Test fun noActionLeavesExactlyTheFirstText() = runTest {
        val reply = "下周二上午八点半还有号，要约吗？"
        val checked = CompletableDeferred<Unit>()
        val streamed = CompletableDeferred<Unit>()
        val model = Script { request ->
            if (request.toolChoice == "required") {
                checked.await()
                call("no_action", "{}")
            } else {
                request.stream(reply)
                streamed.await()
                text(reply)
            }
        }
        val store = LoopStore()
        val log = mutableListOf<String>()
        val agent = managedAgent(store, model, actCheck = true, log = { log += it })
        agent.send("下周二上午还有号吗")
        runCurrent()
        // The words stream at once, as for any reply; nothing is stored yet.
        assertEquals(emptyList<PersonalMessage>(), store.assistant())
        assertEquals(reply, agent.preview.value)
        streamed.complete(Unit)
        runCurrent()
        assertTrue(store.assistant().isEmpty())
        assertTrue(model.requests.last().isCheck)
        assertEquals(reply, agent.preview.value)
        checked.complete(Unit)
        runCurrent()
        assertEquals(listOf(reply), store.assistant().map { it.text })
        assertTrue(store.state.value.messages.none { it.error })
        assertEquals("", agent.preview.value)
        assertFalse(agent.busy.value)

        // The check: the turn so far, the reply, one note from the app; the whole catalogue plus no_action; a required call.
        assertEquals(2, model.requests.size)
        val (turn, check) = model.requests
        assertNull(turn.toolChoice)
        assertEquals("required", check.toolChoice)
        assertEquals(turn.tools.map { it.name } + "no_action", check.tools.map { it.name })
        assertEquals(listOf("下周二上午还有号吗", reply, PersonalAgent.ACT_CHECK), check.texts)
        assertEquals(Role.User to Author.Mika, check.messages.last().let { it.role to it.author })
        assertEquals(turn.system, check.system)
        assertTrue(log.single().endsWith(" act_check=1 acted=0"))

        // Nothing of it is stored or shown to the model again.
        assertTrue(store.state.value.messages.all { it.toolCalls.isEmpty() })
        agent.send("好")
        runCurrent()
        val next = model.requests[2]
        assertEquals(listOf("下周二上午还有号吗", reply, "好"), next.texts)
        assertTrue(next.calls.isEmpty())
    }

    @Test fun anActedOnPromiseNeverAppearsAndTheClosingReplyHasTheCard() = runTest {
        val promise = "我先给你出周二 8 点半的新卡，卡出来后点同意就能约上。"
        val closing = "约好了，下周二早上八点半抽血。"
        val hospital = Hospital { ConfirmGrant.Approved(LoopFixtures.TOKEN) }
        var checks = 0
        var steps = 0
        val model = Script { request ->
            when {
                request.toolChoice == "required" -> if (++checks == 1) call("booking_propose", """{"items":[{"service":"lab","date":"2026-12-01","time":"08:30"}]}""")
                    else call("no_action", "{}")
                else -> when (++steps) {
                    1 -> text(promise)
                    2 -> text(closing)
                    else -> text("好的。")
                }
            }
        }
        val store = LoopStore()
        val log = mutableListOf<String>()
        val agent = managedAgent(store, model, registry = hospital.registry, actCheck = true, log = { log += it })
        agent.send("那帮我把下周二上午的抽血也约上，8点半")
        runCurrent()

        // The native confirmation ran from the act-check's call, and the app submitted on consent.
        assertEquals(listOf("booking_propose", "booking_submit"), hospital.received.map { it.first })
        assertEquals(1, hospital.shown.size)
        val answer = store.assistant().single()
        assertEquals(closing, answer.text)
        assertEquals("", agent.preview.value)
        assertEquals(listOf("card_0123456789ab"), answer.cardIds)
        assertTrue(store.state.value.messages.none { it.error })
        assertTrue(log.single().endsWith(" act_check=1 acted=1"))

        // The closing step continued from the check: the note, the call and both results.
        assertEquals(3, model.requests.size)
        val last = model.requests[2]
        assertNull(last.toolChoice)
        assertTrue(PersonalAgent.ACT_CHECK in last.texts)
        assertEquals(listOf("booking_propose", "booking_submit"), last.calls.map { it.name })
        assertEquals(turnTools(model.requests[0]), turnTools(last))

        // Replays retain the actual calls without storing the tentative promise.
        assertEquals(listOf("booking_propose", "booking_submit"),
            store.state.value.messages.first { it.role == "user" }.toolCalls.map { it.call.name })
        agent.send("好的")
        runCurrent()
        val next = model.requests[3]
        assertEquals(listOf(Role.User, Role.Assistant, Role.Tool, Role.Assistant, Role.Tool, Role.Assistant, Role.User), next.messages.map { it.role })
        assertFalse(promise in next.texts)
        assertEquals("booking_propose", next.messages[1].parts.filterIsInstance<Part.ToolCall>().single().name)
        assertEquals("booking_submit", next.messages[3].parts.filterIsInstance<Part.ToolCall>().single().name)
        assertEquals(listOf(Part.Text(closing)), next.messages[5].parts)
        assertFalse(PersonalAgent.ACT_CHECK in next.texts)
    }

    private fun turnTools(request: LoopRequest) = request.tools.map { it.name }

    @Test fun aTurnThatCalledAToolGetsNoActCheck() = runTest {
        var steps = 0
        val model = Script { if (++steps == 1) call("delegate_task", """{"title":"看看手机","goal":"看看手机上有什么好玩的"}""") else text("好，我去看看。") }
        val store = LoopStore()
        val log = mutableListOf<String>()
        val agent = managedAgent(store, model, actCheck = true, log = { log += it })
        agent.send("帮我看看手机上有啥好玩的")
        runCurrent()
        assertEquals(2, model.requests.size)
        assertTrue(model.requests.none { it.toolChoice != null || it.isCheck || it.tools.any { tool -> tool.name == "no_action" } })
        assertEquals(listOf("好，我去看看。"), store.assistant().map { it.text })
        assertTrue(log.single().endsWith(" act_check=0 acted=0"))
    }

    @Test fun aRejectedRequiredChoiceFallsBackToTheModelsOwnChoice() = runTest {
        var steps = 0
        val model = Script { request ->
            when {
                request.toolChoice == "required" -> throw ModelError.Server(400, "tool_choice required is not supported")
                request.isCheck -> call("delegate_task", """{"title":"看看手机","goal":"看看手机上有什么好玩的"}""")
                ++steps == 1 -> text("我去手机上看看。")
                else -> text("开始看了。")
            }
        }
        val store = LoopStore()
        val agent = managedAgent(store, model, actCheck = true)
        agent.send("帮我看看手机上有啥好玩的")
        runCurrent()
        assertEquals(listOf(null, "required", null, null), model.requests.map { it.toolChoice })
        assertTrue(model.requests[2].isCheck && model.requests[2].tools.any { it.name == "no_action" })
        assertEquals(1, store.state.value.tasks.size)
        assertEquals(listOf("开始看了。"), store.assistant().map { it.text })
        assertTrue(store.state.value.messages.none { it.error })
    }

    @Test fun aFailedOrSlowActCheckAddsNothingAndShowsNoError() = runTest {
        val reply = "我去手机上看看。"
        // The required step and its fallback both fail.
        val failing = Script { request -> if (request.isCheck) throw ModelError.Network() else text(reply) }
        val failed = LoopStore()
        managedAgent(failed, failing, actCheck = true).send("帮我看看手机上有啥好玩的")
        runCurrent()
        assertEquals(3, failing.requests.size)
        assertEquals(listOf(reply), failed.assistant().map { it.text })
        assertTrue(failed.state.value.messages.none { it.error || it.systemType != null })

        // The model answers the check with words, or names a tool together with no_action: nothing is done.
        for (answer in listOf(text("不需要。"), ModelReply(listOf(Part.ToolCall("a", "delegate_task", "{}"), Part.ToolCall("b", "no_action", "{}")), StopReason.ToolUse, null))) {
            val model = Script { request -> if (request.isCheck) answer else text(reply) }
            val store = LoopStore()
            managedAgent(store, model, actCheck = true).send("帮我看看手机上有啥好玩的")
            runCurrent()
            assertEquals(listOf(reply), store.assistant().map { it.text })
            assertTrue(store.state.value.tasks.isEmpty())
        }

        // The check never comes back: the turn ends on its own bound, with the reply as it was.
        val hanging = Script { request -> if (request.isCheck) awaitCancellation() else text(reply) }
        val slow = LoopStore()
        val agent = managedAgent(slow, hanging, actCheck = true)
        agent.send("帮我看看手机上有啥好玩的")
        runCurrent()
        assertTrue(slow.assistant().isEmpty())
        assertTrue(agent.busy.value)
        advanceTimeBy(31_000)
        runCurrent()
        assertFalse(agent.busy.value)
        assertEquals(listOf(reply), slow.assistant().map { it.text })
        assertTrue(slow.state.value.messages.none { it.error })
    }

    @Test fun theStockChatHasNoActCheck() = runTest {
        val model = Script { text("好。") }
        val agent = PersonalAgent(LoopStore(), backgroundScope, { model }, LoopActions())
        agent.send("帮我看看手机上有啥好玩的")
        runCurrent()
        assertEquals(1, model.requests.size)
    }
}
