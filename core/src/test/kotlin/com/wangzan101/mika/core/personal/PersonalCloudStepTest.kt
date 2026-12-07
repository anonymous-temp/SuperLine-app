package com.wangzan101.mika.core.personal

import com.superline.core.cloud.CloudStart
import com.wangzan101.mika.core.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/**
 * Cloud errands (docs/design/cloud-local-phones.md): the chat model chooses where a step runs with delegate_task's `where`.
 * Code only reads the enum it chose; a cloud the server cannot use now runs the step on this phone and says so.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PersonalCloudStepTest {
    private class CloudActions(private val errand: String?, val base: LoopActions = LoopActions()) : PersonalActions by base {
        val cloud = mutableListOf<Triple<String, String, String>>()
        val stopped = mutableListOf<String>()
        var startResult: CloudStart = errand?.let { CloudStart.Accepted(it) } ?: CloudStart.Refused
        override suspend fun startCloud(requestId: String, goal: String, title: String): CloudStart {
            cloud += Triple(requestId, goal, title)
            return startResult
        }
        // A replay is recorded like a start: the delegate would otherwise answer it with its own default.
        override suspend fun replayCloud(requestId: String, goal: String, title: String): CloudStart = startCloud(requestId, goal, title)
        override fun cancelCloud(errand: String): String {
            stopped += errand
            return "已请求停止云手机上那一步。"
        }
    }

    private fun TestScope.agent(
        store: LoopStore, model: ChatModel, actions: PersonalActions, offered: Boolean, scope: CoroutineScope = backgroundScope,
    ) =
        PersonalAgent(store, scope, { model }, actions, promptContext = LoopFixtures.context, serverMemory = LoopMemory(),
            toolRegistry = LoopFixtures.offeredOnly, managedTasks = true, cloudErrands = { offered })

    private fun delegate(where: String?) = buildJsonObject {
        put("title", "找烤串店"); put("goal", "在美团外卖上找评分高的烤串店，比较三家"); put("server_followup", "")
        where?.let { put("where", it) }
    }.toString()

    private fun Script.offeredDelegate(): ToolSpec = requests.first().tools.single { it.name == "delegate_task" }

    @Test fun withoutTheServersOfferTheToolIsTheOneOfOneOhFive() = runTest {
        val model = Script { request -> if (request.toolResult == null) call("delegate_task", delegate("cloud")) else text("好。") }
        val actions = CloudActions("err_0123456789abcdef")
        val store = LoopStore()
        agent(store, model, actions, offered = false).send("帮我找家烤串店")
        runCurrent()
        val schema = Json.parseToJsonElement(model.offeredDelegate().parametersJsonSchema).jsonObject
        assertFalse("where" in schema.getValue("properties").jsonObject)
        // A `where` the model sends anyway is not acted on: the step runs here, as before.
        assertTrue(actions.cloud.isEmpty())
        assertEquals(1, actions.base.started.size)
        assertNull(store.state.value.tasks.single().cloudErrand)
        assertEquals(jsonObjectOf("task_id" to store.state.value.tasks.single().id), toolResult(model))
    }

    @Test fun theModelSendsAStepToTheCloud() = runTest {
        val model = Script { request -> if (request.toolResult == null) call("delegate_task", delegate("cloud")) else text("我在云手机上帮你比一比。") }
        val actions = CloudActions("err_0123456789abcdef")
        val store = LoopStore()
        agent(store, model, actions, offered = true).send("帮我在美团外卖找评分高的烤串店，挑一家我确认后下单")
        runCurrent()
        val spec = model.offeredDelegate()
        val place = Json.parseToJsonElement(spec.parametersJsonSchema).jsonObject.getValue("properties").jsonObject.getValue("where").jsonObject
        assertEquals(listOf("local", "cloud"), place.getValue("enum").jsonArray.map { it.jsonPrimitive.content })
        assertTrue("where" in Json.parseToJsonElement(spec.parametersJsonSchema).jsonObject.getValue("required").jsonArray.map { it.jsonPrimitive.content })
        assertTrue(spec.description.contains("where=cloud") && spec.description.contains("where=local"))
        val task = store.state.value.tasks.single()
        assertEquals("err_0123456789abcdef", task.cloudErrand)
        assertEquals(Triple(task.id, "在美团外卖上找评分高的烤串店，比较三家", "找烤串店"), actions.cloud.single())
        // Nothing starts on this phone, and the chat follows the step as its live task.
        assertTrue(actions.base.started.isEmpty())
        assertFalse(task.terminal)
        assertEquals(task.id, store.state.value.messages.single { it.role == "task" }.taskId)
        assertEquals(jsonObjectOf("task_id" to task.id, "where" to "cloud"), toolResult(model))
        assertEquals("我在云手机上帮你比一比。", store.state.value.messages.last().text)
    }

    @Test fun aCloudThatCannotTakeTheStepRunsItHereAndTellsTheModel() = runTest {
        val model = Script { request -> if (request.toolResult == null) call("delegate_task", delegate("cloud")) else text("我在你手机上办。") }
        val actions = CloudActions(errand = null)
        val store = LoopStore()
        agent(store, model, actions, offered = true).send("帮我找家烤串店")
        runCurrent()
        assertEquals(1, actions.cloud.size)
        val task = store.state.value.tasks.single()
        assertNull(task.cloudErrand)
        assertEquals(task.conversationId, actions.base.started.single().first)
        assertEquals(jsonObjectOf("task_id" to task.id, "where" to "local", "note" to PersonalAgent.CLOUD_UNAVAILABLE), toolResult(model))
    }

    @Test fun lostCloudReplySurvivesRestartAndReplaysTheSameRequestWithoutLocalExecution() = runTest {
        val model = Script { request -> if (request.toolResult == null) call("delegate_task", delegate("cloud")) else text("还在确认。") }
        val offline = CloudActions(null).apply { startResult = CloudStart.Unknown }
        val store = LoopStore()
        val firstProcess = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job]))
        agent(store, model, offline, offered = true, scope = firstProcess).send("Find something for me")
        runCurrent()
        val pending = store.state.value.tasks.single()
        assertTrue(pending.cloudStartPending)
        assertTrue(offline.base.started.isEmpty())

        firstProcess.cancel()
        val resumed = LoopStore(store.state.value)
        val online = CloudActions("err_0123456789abcdef")
        agent(resumed, Script { text("Done") }, online, offered = true)
        testScheduler.advanceTimeBy(2_001)
        runCurrent()
        assertEquals(offline.cloud.single(), online.cloud.single())
        assertEquals("err_0123456789abcdef", resumed.state.value.tasks.single().cloudErrand)
        assertFalse(resumed.state.value.tasks.single().cloudStartPending)
        assertTrue(online.base.started.isEmpty())
    }

    @Test fun aLocalStepStaysOnThisPhone() = runTest {
        val model = Script { request -> if (request.toolResult == null) call("delegate_task", delegate("local")) else text("好。") }
        val actions = CloudActions("err_0123456789abcdef")
        agent(LoopStore(), model, actions, offered = true).send("帮我在美团下单")
        runCurrent()
        assertTrue(actions.cloud.isEmpty())
        assertEquals(1, actions.base.started.size)
    }

    @Test fun stoppingACloudStepStopsItOnTheServerAndItTakesNoAmendment() = runTest {
        val cloudTask = PersonalTask("t1", "c1", "找烤串店", "找烤串店", "u0", 1, status = "running", cloudErrand = "err_0123456789abcdef")
        var step = 0
        val model = Script { request ->
            when (++step) {
                1 -> call("revise_task", """{"task_id":"t1","instruction":"只要三家"}""")
                2 -> call("cancel_task", """{"task_id":"t1"}""")
                else -> text("停了。")
            }
        }
        val actions = CloudActions("err_0123456789abcdef")
        val store = LoopStore(PersonalState(greetingShown = true, tasks = listOf(cloudTask)))
        agent(store, model, actions, offered = true).send("别找了")
        runCurrent()
        assertTrue(model.requests[1].toolResult!!.isError)
        assertEquals(listOf("err_0123456789abcdef"), actions.stopped)
        assertTrue(actions.base.started.isEmpty())
    }

    @Test fun aFinishedCloudStepGivesTheChatOneTurnWithItsHandover() = runTest {
        val handover = """{"summary":"老王烤串评分最高","found":[{"title":"老王烤串","link":"imeituan://www.meituan.com/shop?id=1"}],"continue":{"app":"美团外卖"}}"""
        val model = Script { text("评分最高的是老王烤串，要选它吗？") }
        val actions = CloudActions("err_0123456789abcdef")
        val original = PersonalMessage("u1", "user", "帮我在美团外卖找评分高的烤串店，挑一家我确认后下单", 1)
        val task = PersonalTask("t1", "c1", "找烤串店", "找烤串店", "u1", 2, status = "running", cloudErrand = "err_0123456789abcdef")
        val store = LoopStore(PersonalState(greetingShown = true, messages = listOf(original), tasks = listOf(task)))
        val agent = agent(store, model, actions, offered = true)
        runCurrent()
        assertTrue(model.requests.isEmpty())
        agent.updateTask("t1", "completed", result = "老王烤串评分最高\n· 老王烤串", cloudHandover = handover)
        runCurrent()
        val turn = model.requests.single()
        assertTrue(turn.system.contains("imeituan://www.meituan.com/shop?id=1"))
        assertTrue(turn.system.contains("云手机上的那一步办完了"))
        // The chat may start the next step itself, on this phone only: the cloud is not offered again.
        val delegate = turn.tools.single { it.name == "delegate_task" }
        assertFalse("where" in Json.parseToJsonElement(delegate.parametersJsonSchema).jsonObject.getValue("properties").jsonObject)
        val done = store.state.value.tasks.single()
        assertTrue(done.followupClaimed)
        assertEquals(handover, done.cloudHandover)
        assertEquals(listOf("老王烤串评分最高\n· 老王烤串", "评分最高的是老王烤串，要选它吗？"),
            store.state.value.messages.filter { it.role == "assistant" }.map { it.text })
        // Later turns still see where the step ran and what it handed over.
        agent.send("就选老王烤串吧")
        runCurrent()
        assertTrue(model.requests.last().system.contains("交接：$handover"))
    }

    // R26: a cloud step that could not be done (here: the time limit) gives the chat one turn to decide what to do instead;
    // one the person stopped does not.
    @Test fun aFailedCloudStepGivesTheChatOneTurnAndAStoppedOneDoesNot() = runTest {
        val model = Script { text("京东要登录才看得到价格，我先在网上帮你查一下这两款的价格。") }
        val actions = CloudActions("err_0123456789abcdef")
        val original = PersonalMessage("u1", "user", "帮我在京东上比一比两款血压计，我选好了再在我手机上下单", 1)
        val failed = PersonalTask("t1", "c1", "京东比血压计", "比血压计", "u1", 2, status = "running", cloudErrand = "err_0123456789abcdef")
        val stopped = PersonalTask("t2", "c2", "找烤串店", "找烤串店", "u1", 3, status = "running", cloudErrand = "err_fedcba9876543210")
        val store = LoopStore(PersonalState(greetingShown = true, messages = listOf(original), tasks = listOf(failed, stopped)))
        val agent = agent(store, model, actions, offered = true)
        runCurrent()
        agent.updateTask("t2", "cancelled", result = "云手机上那一步停了。")
        runCurrent()
        assertTrue(model.requests.isEmpty())
        agent.updateTask("t1", "failed", result = "云手机上这一步超过了时间，没办完。")
        runCurrent()
        val turn = model.requests.single()
        assertTrue(turn.system.contains("云手机上的那一步没办成"))
        assertFalse(turn.system.contains("云手机上的那一步办完了"))
        val delegate = turn.tools.single { it.name == "delegate_task" }
        assertFalse("where" in Json.parseToJsonElement(delegate.parametersJsonSchema).jsonObject.getValue("properties").jsonObject)
        assertTrue(store.state.value.tasks.first { it.id == "t1" }.followupClaimed)
        assertEquals("京东要登录才看得到价格，我先在网上帮你查一下这两款的价格。",
            store.state.value.messages.last { it.role == "assistant" }.text)
    }

    // R26: two cloud steps from one message (seen on the lab: the chat delegated the same comparison twice). The first
    // result may start the next step; the second is information only, so the person's phone does not get a second task.
    @Test fun aSecondCloudResultForTheSameMessageIsInformationOnly() = runTest {
        val model = Script { text("两路结果都在上面了，价格要登录才看得到。") }
        val actions = CloudActions("err_0123456789abcdef")
        val original = PersonalMessage("u1", "user", "帮我在京东上比一比两款血压计，我选好了再在我手机上下单", 1)
        val first = PersonalTask("t1", "c1", "京东比血压计", "比血压计", "u1", 2, status = "running", cloudErrand = "err_0123456789abcdef")
        val second = PersonalTask("t2", "c2", "京东比血压计", "比血压计", "u1", 3, status = "running", cloudErrand = "err_fedcba9876543210")
        val store = LoopStore(PersonalState(greetingShown = true, messages = listOf(original), tasks = listOf(first, second)))
        val agent = agent(store, model, actions, offered = true)
        runCurrent()
        agent.updateTask("t1", "completed", result = "欧姆龙 U30 ¥299")
        runCurrent()
        assertTrue(model.requests.last().tools.any { it.name == "delegate_task" })
        assertFalse(model.requests.last().system.contains("同一句话交出去的另一步已经接着办了"))
        agent.updateTask("t2", "completed", result = "欧姆龙 U724J、鱼跃 670A")
        runCurrent()
        assertEquals(2, model.requests.size)
        val later = model.requests.last()
        assertTrue(later.tools.none { it.name == "delegate_task" })
        assertTrue(later.system.contains("同一句话交出去的另一步已经接着办了"))
        assertTrue(store.state.value.tasks.all { it.followupClaimed })
    }

    private fun toolResult(model: Script): JsonObject =
        Json.parseToJsonElement(checkNotNull(model.requests.last().toolResult).content).jsonObject

    private fun jsonObjectOf(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })
}
