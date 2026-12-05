package com.superline.app.cloud

import com.superline.app.bootstrap.CloudErrandsConfig
import com.superline.app.bootstrap.ExecutorConfig
import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.bootstrap
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import com.superline.core.cloud.CloudErrandView
import com.superline.core.cloud.CloudStart
import com.wangzan101.mika.chat.ui.ExchangeStatus
import com.wangzan101.mika.chat.ui.StepState
import com.wangzan101.mika.core.agent.GateReason
import com.wangzan101.mika.core.agent.RunProgress
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.personal.PersonalTask
import com.wangzan101.mika.task.hasStartedTaskSteps
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

/** Cloud errands (docs/design/cloud-local-phones.md) on the person's phone and in executor mode. */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudErrandsTest {
    private val id = "err_0123456789abcdef"

    private fun reading(status: String, vararg events: Pair<Long, String>, extra: String = ""): JsonObject = Json.parseToJsonElement(
        """{"errand":{"id":"$id","status":"$status","title":"找烤串店","events":[${events.joinToString(",") { (seq, title) ->
            """{"seq":$seq,"at":"x","title":"$title"}""" }}]$extra}}""").jsonObject

    private class FakeApi(
        val starts: MutableList<() -> JsonObject?> = mutableListOf(),
        val reads: MutableList<() -> JsonObject> = mutableListOf(),
    ) : CloudErrandApi {
        val asked = mutableListOf<Triple<Long, String?, Int>>()
        val stopped = mutableListOf<String>()
        override suspend fun start(requestId: String, goal: String, title: String) = starts.removeAt(0).invoke()
        override suspend fun read(errand: String, after: Long, status: String?, wait: Int): JsonObject {
            asked += Triple(after, status, wait)
            return reads.removeAt(0).invoke()
        }
        override suspend fun stop(errand: String): JsonObject {
            stopped += errand
            return Json.parseToJsonElement("""{"errand":{"id":"$errand","status":"cancelled","title":"找烤串店","events":[],"reason":"stopped"}}""").jsonObject
        }
        override suspend fun watch(errand: String, watching: Boolean) = Unit
        override suspend fun frame(errand: String, after: Long, wait: Int): Pair<Long, ByteArray>? = null
    }

    @Test fun preparingAndQueueStatesDoNotCountAsStarted() {
        assertFalse(hasStartedTaskSteps(null))
        assertFalse(hasStartedTaskSteps(TaskState.Running(0, "Preparing")))
        assertFalse(hasStartedTaskSteps(TaskState.Held(GateReason.queued("Waiting"))))
        assertTrue(hasStartedTaskSteps(TaskState.Running(1, "")))
        assertTrue(hasStartedTaskSteps(TaskState.Running(0, "", progress = RunProgress.Replay(1, 2))))
    }

    @Test fun aStepStartsOnTheCloudAndIsFollowedUntilItEnds() = runTest {
        val api = FakeApi(
            starts = mutableListOf({ reading("assigned") }),
            reads = mutableListOf(
                { reading("running", 1L to "打开浏览器") },
                { reading("running", 2L to "搜索烤串") },
                { reading("completed", extra = ""","handover":{"summary":"老王烤串评分最高","found":["老王烤串"],"continue":{}}""") },
            ),
        )
        val cloud = CloudErrands(api, { true }, backgroundScope, pause = {})
        assertEquals(CloudStart.Accepted(id), cloud.start("task-0001", "在美团外卖上找评分高的烤串店", "找烤串店"))
        runCurrent()
        val view = checkNotNull(cloud.view(id))
        assertEquals("completed", view.status)
        assertEquals(listOf("打开浏览器", "搜索烤串"), view.events.map { it.title })
        assertEquals("老王烤串评分最高\n· 老王烤串", view.resultText())
        // Each reading asks only for what came after the last one it holds, and says the status it last saw.
        assertEquals(listOf(Triple(0L, "assigned", 15), Triple(1L, "running", 15), Triple(2L, "running", 15)), api.asked)
    }

    @Test fun whenTheCloudCannotTakeTheStepItRunsOnThisPhone() = runTest {
        assertEquals(CloudStart.Refused, CloudErrands(FakeApi(), { false }, backgroundScope).start("task-0001", "找烤串店", "找烤串店"))
        assertEquals(CloudStart.Refused, CloudErrands(FakeApi(starts = mutableListOf({ null })), { true }, backgroundScope).start("task-0001", "x", "x"))
        val down = FakeApi(starts = mutableListOf({ throw IOException("down") }, { throw IOException("down") }))
        assertEquals(CloudStart.Unknown, CloudErrands(down, { true }, backgroundScope).start("task-0001", "x", "x"))
        // A lost reply is asked once more with the same request id; the server answers with the same step.
        val lost = FakeApi(starts = mutableListOf({ throw IOException("lost") }, { reading("queued", extra = ""","queue_position":1""") }),
            reads = mutableListOf({ reading("cancelled") }))
        val cloud = CloudErrands(lost, { true }, backgroundScope, pause = {})
        assertEquals(CloudStart.Accepted(id), cloud.start("task-0001", "x", "x"))
        assertEquals("云手机正忙，前面还有 1 件，轮到就开始", checkNotNull(cloud.view(id)).progressLine())
        val malformed = FakeApi(starts = mutableListOf({ Json.parseToJsonElement("""{"errand":{"id":"bad"}}""").jsonObject }))
        assertEquals(CloudStart.Unknown, CloudErrands(malformed, { true }, backgroundScope).start("task-0001", "x", "x"))
    }

    @Test fun aStepThatIsGoneOrStoppedEnds() = runTest {
        val api = FakeApi(starts = mutableListOf({ reading("running") }), reads = mutableListOf({ throw SuperlineHttpError(404) }))
        val cloud = CloudErrands(api, { true }, backgroundScope, pause = {})
        cloud.start("task-0001", "x", "x")
        runCurrent()
        assertEquals("failed", cloud.view(id)?.status)
        val stopping = CloudErrands(FakeApi(starts = mutableListOf({ reading("running") }),
            reads = mutableListOf({ reading("running") }, { reading("running") }, { reading("running") })), { true }, backgroundScope,
            pause = { yield() })
        stopping.start("task-0002", "x", "x")
        stopping.stop(id)
        runCurrent()
        assertEquals("cancelled", stopping.view(id)?.status)
        assertEquals("云手机上那一步停了。", stopping.view(id)?.resultText())
    }

    @Test fun theTaskRowShowsTheCloudsStepsAndFramesOnlyWhileWatched() {
        val task = PersonalTask("t1", "c1", "找烤串店", "在美团外卖上找评分高的烤串店", "u1", 42, status = "running", cloudErrand = id)
        val running = CloudErrandView(id, "running", "找烤串店", listOf(CloudErrandView.Event(1, "打开浏览器"), CloudErrandView.Event(2, "搜索烤串")))
        val ex = cloudExchange(task, running)
        assertEquals(listOf("打开浏览器", "搜索烤串"), ex.steps.map { it.title })
        assertEquals(listOf(StepState.Ok, StepState.Run), ex.steps.map { it.state })
        assertEquals("在云手机上：搜索烤串", ex.line)
        assertEquals(ExchangeStatus.Working, ex.status)
        assertTrue(ex.live)
        assertEquals(42L, ex.startedAt)
        assertEquals("在云手机上准备开始", cloudExchange(task, null).line)
        assertEquals(listOf(StepState.Ok), cloudExchange(task, running.copy(status = "completed", events = running.events.take(1))).steps.map { it.state })
        assertTrue(cloudFramesWanted(started = true, closed = false))
        assertFalse(cloudFramesWanted(started = false, closed = false))
        assertFalse(cloudFramesWanted(started = true, closed = true))
    }

    @Test fun theExecutorReportsHowAStepEndedWithItsHandover() {
        val reply = "找到三家。\n{\"summary\":\"老王烤串评分最高\",\"found\":[\"老王烤串\"],\"continue\":{\"app\":\"美团外卖\"}}"
        val done = stepOutcome("done", null, reply, null)
        assertEquals("completed", done.status)
        assertEquals("找到三家。", done.text)
        assertEquals("美团外卖", done.handover?.proceed?.app)
        val wire = done.toJson()
        assertEquals(setOf("status", "result", "handover"), wire.keys)
        assertEquals("completed", wire.getValue("status").jsonPrimitive.content)
        assertEquals("partial", stepOutcome("done", "partial", reply, null).status)
        assertEquals("failed", stepOutcome("done", "not_possible", "办不了", null).status)
        assertEquals("failed", stepOutcome("failed", null, "出错了", null).status)
        assertEquals("cancelled", stepOutcome("cancelled", null, "停了", CloudExecutor.STOP_SERVER).status)
        assertEquals("cancelled", stepOutcome("cancelled", null, "停了", null).status)
        // A page only a person can pass ends the step with what it found so far.
        assertEquals("partial", stepOutcome("cancelled", null, reply, CloudExecutor.STOP_NEEDS_PERSON).status)
        assertEquals("failed", stepOutcome("cancelled", null, "超时", CloudExecutor.STOP_TIME).status)
        assertEquals(setOf("status", "result"), stepOutcome("done", null, "没找到。", null).toJson().keys)
    }

    @Test fun onlyTheServerMarksAnExecutorAndOffersTheCloud(): Unit = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val base = server.bootstrap().trimEnd().dropLast(1)
            server.enqueue(MockResponse().setBody(base + """,
                "executor":{"label":"云手机一号","frame":{"interval_ms":1000,"max_edge":480,"quality":50}}}"""))
            val executor = client.bootstrap()
            assertEquals(ExecutorConfig("云手机一号", ExecutorConfig.Frame(1000, 480, 50)), executor.executor)
            assertNull(executor.cloudErrands)
            server.enqueue(MockResponse().setBody(base + """,
                "cloud_errands":{"enabled":true}}"""))
            val person = client.bootstrap()
            assertEquals(CloudErrandsConfig(true), person.cloudErrands)
            assertNull(person.executor)
            // An older server, or a malformed block: no cloud, no executor mode (the 1.0.5 behaviour).
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            val old = client.bootstrap()
            assertNull(old.executor)
            assertNull(old.cloudErrands)
            server.enqueue(MockResponse().setBody(base + """,
                "executor":"yes","cloud_errands":[true]}"""))
            val malformed = client.bootstrap()
            assertNull(malformed.executor)
            assertNull(malformed.cloudErrands)
        }
    }

    @Test fun framesComeAsJpegWithTheirNumberAndAStepIdIsChecked(): Unit = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val jpeg = byteArrayOf(-1, -40, -1, 0, 1, 2)
            server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setHeader("X-Frame-Seq", "7").setBody(Buffer().write(jpeg)))
            val frame = checkNotNull(client.errandFrame(id, 6, 10))
            assertEquals(7L, frame.first)
            assertArrayEquals(jpeg, frame.second)
            val request = server.takeRequest()
            assertEquals("/app/v1/errands/$id/frame?after=6&wait=10", request.path)
            assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
            server.enqueue(MockResponse().setResponseCode(204))
            assertNull(client.errandFrame(id, 7, 10))
            server.takeRequest()
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"cloud_unavailable","reason":"no_executor"}}"""))
            assertNull(client.startErrand("task-0001", "找烤串店", "找烤串店"))
            val started = server.takeRequest()
            assertEquals("/app/v1/errands", started.path)
            assertEquals(setOf("request_id", "goal", "title"), Json.parseToJsonElement(started.body.readUtf8()).jsonObject.keys)
            server.enqueue(MockResponse().setResponseCode(503).setBody("Upstream unavailable"))
            assertThrows(SuperlineHttpError::class.java) {
                runBlocking { client.startErrand("task-0001", "goal", "title") }
            }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.errandFrame("../x", 0, 0) } }
        }
    }
}
