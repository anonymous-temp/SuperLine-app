package com.superline.app.voice

import com.superline.app.bootstrap.ManagedVoice
import com.wangzan101.mika.calls.VolcRealtimeException
import com.wangzan101.mika.core.personal.PersonalTask
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RealtimeCallTest {
    private val api = "https://api.example.test/"

    private fun block(url: String, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("url", url)
        put("protocol", "openai-realtime")
        put("model", "qwen3.5-omni-flash-realtime")
        put("input_sample_rate", 16000)
        put("output_sample_rate", 24000)
        put("calls_url", "https://api.example.test/app/v1/realtime/calls")
        put("max_seconds", 1800)
        extra()
    }

    @Test fun onlyOurRelayOnTheApiHostAndPortIsUsed() {
        val endpoint = RealtimeCallEndpoint.from(block("wss://api.example.test/v1/realtime"), api)!!
        assertEquals("https://api.example.test/v1/realtime", endpoint.url.toString())
        assertEquals("qwen3.5-omni-flash-realtime", endpoint.model)
        for (url in listOf(
            "wss://other.example.test/v1/realtime",
            "wss://api.example.test:8443/v1/realtime",
            "wss://api.example.test/v1/realtime?model=x",
            "wss://api.example.test/v1/realtime/",
            "wss://api.example.test/inputbase/voice-input/realtime",
            "ws://api.example.test/v1/realtime",
            "https://api.example.test/v1/realtime",
            "wss://user@api.example.test/v1/realtime",
            " wss://api.example.test/v1/realtime",
        )) assertNull(url, RealtimeCallEndpoint.from(block(url), api))
        // A plain-HTTP lab API is paired with ws:// on its own host and port, never with another scheme.
        assertNotNull(RealtimeCallEndpoint.from(block("ws://10.0.2.2:8791/v1/realtime"), "http://10.0.2.2:8791/"))
        assertNull(RealtimeCallEndpoint.from(block("wss://10.0.2.2:8791/v1/realtime"), "http://10.0.2.2:8791/"))
    }

    @Test fun anotherProtocolOrOutputRateOrNoBlockMeansTheOrdinaryCall() {
        val url = "wss://api.example.test/v1/realtime"
        assertNull(RealtimeCallEndpoint.from(block(url) { put("protocol", "volc-duplex") }, api))
        assertNull(RealtimeCallEndpoint.from(block(url) { put("output_sample_rate", 16000) }, api))
        assertNull(RealtimeCallEndpoint.from(JsonPrimitive(url), api))
        assertNull(RealtimeCallEndpoint.from(null, api))
        assertNull(RealtimeCallEndpoint.from(buildJsonObject { put("protocol", "openai-realtime") }, api))
        // The fields the server owns are not checked: a block with only the URL works, a strange model name is dropped.
        assertNotNull(RealtimeCallEndpoint.from(buildJsonObject { put("url", url) }, api))
        assertNull(RealtimeCallEndpoint.from(block(url) { put("model", "two words") }, api)!!.model)
    }

    @Test fun anUnexpectedRealtimeBlockNeverFailsTheVoiceBlock() {
        val json = Json { ignoreUnknownKeys = true }
        val relay = "wss://api.example.test/inputbase/voice-input/realtime"
        val odd = json.decodeFromString(ManagedVoice.serializer(), """{"realtime_url":"$relay","realtime_call":"later"}""")
        assertEquals(relay, odd.realtimeUrl)
        assertNull(RealtimeCallEndpoint.from(odd.realtimeCall, api))
        val before = json.decodeFromString(ManagedVoice.serializer(), """{"realtime_url":"$relay"}""")
        assertNull(before.realtimeCall)
        val offered = json.decodeFromString(ManagedVoice.serializer(),
            """{"realtime_url":"$relay","realtime_call":{"url":"wss://api.example.test/v1/realtime","protocol":"openai-realtime","output_sample_rate":24000,"later_field":[1,2]}}""")
        assertNotNull(RealtimeCallEndpoint.from(offered.realtimeCall, api))
    }

    @Test fun phoneToolsAreThePersonalAgentsOwnWithinTheServersLimits() {
        val specs = RealtimeCallTools.specs()
        assertEquals(listOf("delegate_task", "revise_task", "cancel_task", "answer_task"), specs.map { it.getValue("name").jsonPrimitive.content })
        assertTrue(specs.size <= 8)
        for (spec in specs) {
            assertEquals("function", spec.getValue("type").jsonPrimitive.content)
            assertTrue(spec.getValue("description").jsonPrimitive.content.length <= 1024)
            val parameters = spec.getValue("parameters").jsonObject
            assertEquals("object", parameters.getValue("type").jsonPrimitive.content)
            assertTrue(parameters.toString().length <= 4096)
        }
        // A server matter after a phone task is done in the call itself, so delegate_task has no server_followup.
        val delegate = specs.first().getValue("parameters").jsonObject
        assertFalse("server_followup" in delegate.getValue("properties").jsonObject)
        assertEquals(listOf("title", "goal"), delegate.getValue("required").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun toolAnswersAreJsonObjectsTheClientCanSend() {
        assertEquals("t1", RealtimeCallTools.result("""{"task_id":"t1"}""").getValue("task_id").jsonPrimitive.content)
        assertEquals("已请求停止", RealtimeCallTools.result("已请求停止").getValue("result").jsonPrimitive.content)
        val long = RealtimeCallTools.result("""{"result":"${"长".repeat(3000)}"}""")
        assertEquals("result_too_long", long.getValue("error").jsonPrimitive.content)
        assertTrue(RealtimeCallTools.unavailable.toString().length <= RealtimeCallTools.MAX_RESULT_CHARS)
        assertEquals("call:rtc_1:turn3", RealtimeCallTools.sourceId("rtc_1", 3))
        assertTrue(RealtimeCallIds.valid("rtc_0123456789abcdef01234567"))
        assertFalse(RealtimeCallIds.valid("../calls"))
    }

    @Test fun aTaskThatComesBackDuringTheCallIsToldOnce() = runBlocking {
        val running = PersonalTask("t1", "c1", "查安卓版本", "看看安卓版本", "s", 0, status = "running")
        val done = running.copy(status = "completed", result = "安卓 14", delivered = true)
        val asking = running.copy(status = "needs_you", detail = "用哪个账号登录？", inputRequestId = "q1")
        assertNull(RealtimeCallTools.taskNote(null, running))
        val note = RealtimeCallTools.taskNote(running, done)!!
        assertTrue(note, note.contains("查安卓版本") && note.contains("安卓 14"))
        assertNull(RealtimeCallTools.taskNote(done, done))
        val question = RealtimeCallTools.taskNote(running, asking)!!
        assertTrue(question, question.contains("answer_task") && question.contains("t1") && question.contains("q1"))
        assertNull(RealtimeCallTools.taskNote(asking, asking))
        // The list the call opened with is what it already knew; only later changes are told.
        assertEquals(1, RealtimeCallTools.taskNotes(flowOf(listOf(done), listOf(running), listOf(done))).toList().size)
    }

    @Test fun aPhoneToolGetsTheWordsOfItsTurnEvenWhenTheTranscriptComesAfterIt() = runBlocking {
        val words = CallTurnWords()
        // Nothing said yet: no wait.
        assertNull(words.await(words.turn, 10_000))
        words.started()
        val turn = words.turn
        val waiting = async { words.await(turn, 5_000) }
        delay(50)
        words.heard("帮我看看手机是安卓几")
        assertEquals("帮我看看手机是安卓几", waiting.await())
        assertEquals("帮我看看手机是安卓几", words.await(turn, 10))
        // A newer turn began: the earlier turn's words are not its words.
        words.started()
        assertNull(words.await(turn, 10))
        // Not heard in time.
        assertNull(words.await(words.turn, 50))
    }

    @Test fun anyFailureBeforeTheSessionIsReadyFallsBackButAHangUpDoesNot() = runBlocking {
        assertEquals("realtime", realtimeOrNull { "realtime" })
        assertNull(realtimeOrNull<String> { throw VolcRealtimeException(VolcRealtimeException.Kind.TIMEOUT) })
        assertNull(realtimeOrNull<String> { throw VolcRealtimeException(VolcRealtimeException.Kind.AUTH, 403) })
        assertNull(realtimeOrNull<String> { throw IOException("refused") })
        assertNull(realtimeOrNull<String> { throw IllegalArgumentException("bad header") })
        try {
            realtimeOrNull<String> { throw CancellationException("hung up") }
            fail("a hang-up must not open the ordinary call")
        } catch (_: CancellationException) {
        }
    }

    @Test fun serverToolsMakeTheCallBusyUntilDone() {
        val activity = RealtimeToolActivity()
        activity.update("a", running = true)
        activity.update("b", running = true)
        activity.update("a", running = false)
        assertTrue(activity.busy.value)
        activity.update("b", running = false)
        assertFalse(activity.busy.value)
        activity.update("c", running = true)
        activity.clear()
        assertFalse(activity.busy.value)
    }
}
