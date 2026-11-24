package com.wangzan101.mika.core.personal

import com.superline.core.mcp.ConfirmGrant
import com.wangzan101.mika.core.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/**
 * R14: what the model is shown of earlier turns. A turn is replayed with the tool calls made in it, so the history
 * reads "called, then said". A transcript written before that record existed is cut from the replay once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PersonalToolReplayTest {
    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.content
    private fun LoopRequest.toolCallMessages() = messages.filter { m -> m.role == Role.Assistant && m.parts.any { it is Part.ToolCall } }
    private fun record(id: String, name: String, args: String, result: String) =
        PersonalToolRecord(Part.ToolCall(id, name, args), Part.ToolResult(id, result, false))

    @Test fun theNextTurnSeesAPastTurnsToolCallsAndResultsBeforeItsReply() = runTest {
        val hospital = Hospital { ConfirmGrant.Approved(LoopFixtures.TOKEN) }
        var step = 0
        val model = Script {
            when (++step) {
                1 -> call("delegate_task", """{"title":"看看手机","goal":"看看手机上有什么好玩的"}""")
                2 -> call("reminder_set", """{"at":"2026-11-25T07:00:00+08:00","text":"空腹抽血"}""")
                3 -> text("好，我去手机上看看，提醒也设了。")
                else -> text("还在看。")
            }
        }
        val store = LoopStore()
        val agent = managedAgent(store, model, registry = hospital.registry, turnOwner = { "subject" })
        agent.send("帮我看看手机上有啥好玩的，再提醒我明早空腹抽血")
        runCurrent()
        val task = store.state.value.tasks.single()
        agent.send("看得怎么样了")
        runCurrent()

        val input = model.requests.last().messages
        assertEquals(listOf(Role.User, Role.Assistant, Role.Tool, Role.Assistant, Role.Tool, Role.Assistant, Role.User), input.map { it.role })
        val delegated = input[1].parts.single() as Part.ToolCall
        assertEquals("delegate_task", delegated.name)
        assertEquals("看看手机上有什么好玩的", Json.parseToJsonElement(delegated.argsJson).jsonObject.string("goal"))
        val started = input[2].parts.single() as Part.ToolResult
        assertEquals(delegated.id, started.callId)
        assertEquals(task.id, Json.parseToJsonElement(started.content).jsonObject.string("task_id"))
        val reminder = input[3].parts.single() as Part.ToolCall
        assertEquals("reminder_set", reminder.name)
        val set = input[4].parts.single() as Part.ToolResult
        assertEquals(reminder.id, set.callId)
        assertTrue("rem_1" in set.content && "\"ok\":true" in set.content)
        assertEquals("好，我去手机上看看，提醒也设了。", (input[5].parts.single() as Part.Text).text)
        assertEquals("看得怎么样了", (input[6].parts.single() as Part.Text).text)

        // The record lives on the patient message of its turn; the bubble and the delivered turn carry only the words.
        val state = store.state.value
        assertEquals(listOf("delegate_task", "reminder_set"), state.messages.first { it.role == "user" }.toolCalls.map { it.call.name })
        assertEquals(listOf("好，我去手机上看看，提醒也设了。", "还在看。"), state.messages.filter { it.role == "assistant" }.map { it.text })
        assertEquals(listOf("帮我看看手机上有啥好玩的，再提醒我明早空腹抽血", "好，我去手机上看看，提醒也设了。"), state.turnOutbox.first().parts.map { it.text })
        assertFalse("delegate_task" in state.turnOutbox.toString() || "rem_1" in state.turnOutbox.toString())
    }

    @Test fun aRecordedCallIsCutToASmallBoundAndStaysValidJson() = runTest {
        val hospital = Hospital { error("no card expected") }
        val goal = "把这件事办完。".repeat(300)
        var step = 0
        val model = Script {
            when (++step) {
                1 -> call("status_read", "{}")
                2 -> call("delegate_task", """{"title":"长任务","goal":"$goal"}""")
                else -> text("好。")
            }
        }
        val store = LoopStore()
        val agent = managedAgent(store, model, registry = hospital.registry)
        agent.send("看看我的情况，再去办那件事")
        runCurrent()
        // In its own turn the model read the whole result.
        assertTrue(checkNotNull(model.requests[1].toolResult).content.length > 3000)
        val records = store.state.value.messages.first { it.role == "user" }.toolCalls
        assertEquals(listOf("status_read", "delegate_task"), records.map { it.call.name })
        for (record in records) {
            assertTrue(record.call.name, record.call.argsJson.length <= 600 && record.result.content.length <= 400)
            Json.parseToJsonElement(record.call.argsJson).jsonObject
            Json.parseToJsonElement(record.result.content).jsonObject
        }
        val read = Json.parseToJsonElement(records[0].result.content).jsonObject
        assertEquals(JsonPrimitive(true), read["ok"])
        assertEquals("2026-12-01", read.getValue("data").jsonObject.string("next_injection"))
        assertEquals(store.state.value.tasks.single().id, Json.parseToJsonElement(records[1].result.content).jsonObject.string("task_id"))
        assertEquals("长任务", Json.parseToJsonElement(records[1].call.argsJson).jsonObject.string("title"))
        // The task itself keeps the whole goal.
        assertEquals(goal, store.state.value.tasks.single().goal)
    }

    @Test fun aTaskWithoutARecordedCallIsReplayedAsTheDelegateTaskCallThatMadeIt() = runTest {
        val task = PersonalTask("0f8fad5b-d9cb-469f-a165-70867728950e", "conversation", "看看手机", "看看手机上有什么好玩的", "u1", 2,
            status = "completed", result = "看完了", delivered = true)
        val store = LoopStore(PersonalState(greetingShown = true, tasks = listOf(task), messages = listOf(
            PersonalMessage("u1", "user", "帮我看看手机上有啥好玩的", 1),
            PersonalMessage("t1", "task", task.title, 2, taskId = task.id),
            PersonalMessage("a1", "assistant", "好，我去看看。", 3),
        )))
        val model = Script { text("看完了，有两个小游戏。") }
        val agent = managedAgent(store, model)
        agent.send("看得怎么样了")
        runCurrent()
        val input = model.requests.single().messages
        assertEquals(listOf(Role.User, Role.Assistant, Role.Tool, Role.Assistant, Role.User), input.map { it.role })
        val call = input[1].parts.single() as Part.ToolCall
        assertEquals("delegate_task", call.name)
        assertTrue(call.id.length <= 40)
        val args = Json.parseToJsonElement(call.argsJson).jsonObject
        assertEquals(task.title to task.goal, args.string("title") to args.string("goal"))
        val result = input[2].parts.single() as Part.ToolResult
        assertEquals(call.id, result.callId)
        assertEquals(task.id, Json.parseToJsonElement(result.content).jsonObject.string("task_id"))
        assertEquals("好，我去看看。", (input[3].parts.single() as Part.Text).text)
        // Nothing was written back: the entry stays a task entry in the chat.
        assertTrue(store.state.value.messages.take(3).all { it.toolCalls.isEmpty() })
    }

    @Test fun aTranscriptWithoutTheMarkerIsCutOnceFromTheModelsHistory() = runTest {
        val json = LoopFixtures.storeJson
        val loaded = decodePersonalState(json, LoopFixtures.R13)
        assertEquals(0, loaded.replayVersion)
        assertEquals(PERSONAL_REPLAY_VERSION, PersonalState().replayVersion)
        val store = LoopStore(loaded)
        val model = Script { text("周四早上八点可以。") }
        val agent = PersonalAgent(store, backgroundScope, { model }, LoopActions())
        runCurrent()
        // Everything the old build wrote is covered; it stays in the chat and the summary is left alone.
        assertEquals(PERSONAL_REPLAY_VERSION, store.state.value.replayVersion)
        assertEquals(2, store.state.value.covered)
        assertEquals(loaded.messages, store.state.value.messages)
        assertEquals(loaded.summary, store.state.value.summary)
        assertTrue(model.requests.isEmpty())
        agent.send("就约八点")
        runCurrent()
        assertEquals(listOf("就约八点"), model.requests.single().texts)
        assertTrue(model.requests.single().calls.isEmpty())

        // The second load carries the marker: nothing more is cut, and this build's own turns are replayed.
        val again = decodePersonalState(json, json.encodeToString(PersonalState.serializer(), store.state.value))
        assertEquals(PERSONAL_REPLAY_VERSION, again.replayVersion)
        val reopened = LoopStore(again)
        val next = Script { text("好。") }
        val restarted = PersonalAgent(reopened, backgroundScope, { next }, LoopActions())
        runCurrent()
        assertEquals(2, reopened.state.value.covered)
        restarted.send("谢谢")
        runCurrent()
        assertEquals(listOf("就约八点", "周四早上八点可以。", "谢谢"), next.requests.single().texts)
    }

    @Test fun aMessageWaitingAtTheUpgradeIsAnsweredWithoutTheOldTranscript() = runTest {
        val waiting = """,{"id":"u2","role":"user","text":"明天几点去","at":4,"handled":false}"""
        val store = LoopStore(decodePersonalState(LoopFixtures.storeJson, LoopFixtures.r13(waiting)))
        val model = Script { text("明天早上八点。") }
        PersonalAgent(store, backgroundScope, { model }, LoopActions())
        runCurrent()
        assertEquals(listOf("明天几点去"), model.requests.single().texts)
        val state = store.state.value
        assertEquals(2, state.covered)
        assertEquals(listOf("u1", "a1", "u2"), state.messages.take(3).map { it.id })
        assertEquals("明天早上八点。", state.messages.last().text)
        assertTrue(state.messages.none { it.error || it.systemType != null })
        assertTrue(state.messages.all { it.handled })
    }

    @Test fun everyReplayedToolCallCarriesTheReasoningFieldOfAThinkingModel() = runTest {
        val tag = ReasoningVia.ReasoningContent.tag("https://model.example/v1/chat/completions")
        val field = Part.Thinking("", tag)
        fun thought(reply: ModelReply) = reply.copy(parts = listOf(Part.Thinking("先想一想", tag)) + reply.parts)
        // An older booking receipt and a task with no recorded call, both stored without any reasoning field.
        val task = PersonalTask("t-old", "conversation", "查网页", "打开医院网站看看门诊时间", "u1", 4)
        val receipt = record("app_1", "booking_submit", """{"proposal_id":"prop_0123456789ab"}""",
            """{"ok":true,"data":{"proposal_id":"prop_0123456789ab","status":"submitted","booking_ids":["bk_1"]}}""")
        val store = LoopStore(PersonalState(greetingShown = true, tasks = listOf(task), messages = listOf(
            PersonalMessage("u0", "user", "帮我约周四抽血", 1, bookingReceipts = listOf(receipt)),
            PersonalMessage("a0", "assistant", "约好了。", 2),
            PersonalMessage("u1", "user", "去医院网站看看门诊时间", 3),
            PersonalMessage("t1", "task", task.title, 4, taskId = task.id),
            PersonalMessage("a1", "assistant", "好，我去看看。", 5),
        )))
        var step = 0
        val model = Script {
            thought(when (++step) {
                1 -> call("delegate_task", """{"title":"看看手机","goal":"看看手机上有什么好玩的"}""")
                2 -> text("好，我去手机上看看。")
                else -> text("还在看。")
            })
        }
        val agent = managedAgent(store, model)
        agent.send("再帮我看看手机上有啥好玩的")
        runCurrent()
        assertEquals(field, store.state.value.reasoningReplay)
        agent.send("看得怎么样了")
        runCurrent()
        fun assertShape(request: LoopRequest) {
            val replayed = request.toolCallMessages()
            assertEquals(listOf("booking_submit", "delegate_task", "delegate_task"), replayed.map { m -> m.parts.filterIsInstance<Part.ToolCall>().single().name })
            for (message in replayed) assertEquals(listOf(field), message.parts.filterIsInstance<Part.Thinking>())
        }
        assertShape(model.requests.last())
        // After a restart the field is known from the stored state, before the model has answered again.
        val restarted = Script { thought(text("在。")) }
        managedAgent(LoopStore(store.state.value), restarted).send("在吗")
        runCurrent()
        assertShape(restarted.requests.single())
        // A model that sends no reasoning gets none back.
        val plain = Script { text("在。") }
        val quiet = LoopStore(store.state.value.copy(reasoningReplay = null))
        managedAgent(quiet, plain).send("在吗")
        runCurrent()
        assertTrue(plain.requests.single().toolCallMessages().all { m -> m.parts.none { it is Part.Thinking } })
    }

    @Test fun aProviderThatRejectsTheReplayedCallsStillGetsTheConversationAsText() = runTest {
        val store = LoopStore(PersonalState(greetingShown = true, messages = listOf(
            PersonalMessage("u1", "user", "提醒我明早空腹抽血", 1, toolCalls = listOf(
                record("c1", "reminder_set", """{"text":"空腹抽血"}""", """{"ok":true,"data":{"id":"rem_1"}}"""))),
            PersonalMessage("a1", "assistant", "设好了。", 2),
        )))
        val model = Script { request ->
            if (request.messages.any { it.role == Role.Tool }) throw ModelError.Server(400, "invalid tool history") else text("在。")
        }
        val log = mutableListOf<String>()
        val agent = managedAgent(store, model, log = { log += it })
        agent.send("在吗")
        runCurrent()
        assertEquals(2, model.requests.size)
        assertEquals(listOf("reminder_set"), model.requests[0].calls.map { it.name })
        assertTrue(model.requests[1].calls.isEmpty())
        assertEquals(listOf("提醒我明早空腹抽血", "设好了。", "在吗"), model.requests[1].texts)
        val last = store.state.value.messages.last()
        assertEquals("在。", last.text)
        assertFalse(last.error)
        assertTrue("tool_replay_rejected" in log)
    }

    @Test fun olderTurnsFallBackToTextWhenTheirCallsDoNotFit() = runTest {
        // About 700 tokens of arguments per recorded call against a budget of 1,200: the newer call fits, the older does not.
        fun big(id: String) = record(id, "checkin", """{"symptoms":"${"痛".repeat(900)}"}""", """{"ok":true}""")
        val store = LoopStore(PersonalState(greetingShown = true, messages = listOf(
            PersonalMessage("u1", "user", "第一件事", 1, toolCalls = listOf(big("older"))),
            PersonalMessage("a1", "assistant", "第一件办了。", 2),
            PersonalMessage("u2", "user", "第二件事", 3, toolCalls = listOf(big("newer"))),
            PersonalMessage("a2", "assistant", "第二件办了。", 4),
        )))
        val model = Script(contextTokens = 0) { text("好。") }
        val agent = PersonalAgent(store, backgroundScope, { model }, LoopActions())
        agent.send("第三件事")
        runCurrent()
        val request = model.requests.single()
        assertEquals(listOf("newer"), request.calls.map { it.id })
        assertEquals(listOf("第一件事", "第一件办了。", "第二件事", "第二件办了。", "第三件事"), request.texts)
    }

    @Test fun aForgottenLineDoesNotComeBackThroughARecordedCall() = runTest {
        val remembered = record("c1", "remember", """{"text":"复诊陪同人是我哥哥"}""", """{"result":"记下了：复诊陪同人是我哥哥。","stage":"Accepted"}""")
        val store = LoopStore(PersonalState(greetingShown = true, messages = listOf(
            PersonalMessage("u1", "user", "记住，复诊陪同人是我哥哥", 1, toolCalls = listOf(remembered)),
            PersonalMessage("a1", "assistant", "记下了。", 2),
        )))
        var step = 0
        // The model names the line in full; the record of this very call must not carry it either.
        val model = Script { if (++step == 1) call("forget_memory", """{"text":"复诊陪同人是我哥哥"}""") else text("好。") }
        val agent = PersonalAgent(store, backgroundScope, { model }, LoopActions(), serverMemory = LoopMemory())
        agent.send("别再记我哥陪我复诊这件事了")
        runCurrent()
        assertTrue(store.state.value.messages.first().toolCalls.isEmpty())
        agent.send("好的")
        runCurrent()
        val shown = model.requests.last()
        assertEquals(listOf("forget_memory" to "{}"), shown.calls.map { it.name to it.argsJson })
        assertEquals("""{"status":"forgotten"}""", shown.messages.flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single().content)
        assertFalse(shown.messages.toString().contains("是我哥哥"))
    }
}
