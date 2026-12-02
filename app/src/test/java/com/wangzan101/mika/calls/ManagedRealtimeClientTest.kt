package com.wangzan101.mika.calls

import com.superline.app.voice.ManagedRealtimeEndpoint
import com.superline.app.voice.ManagedRealtimeListener
import com.superline.app.voice.RealtimeCallTools
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** superline: The realtime client against our server's relay (round 25), on a local WebSocket; no provider is reached. */
class ManagedRealtimeClientTest {
    private class Events : ManagedRealtimeListener {
        val started = Channel<String>(4)
        val tools = Channel<Pair<String, Boolean>>(4)
        val ended = Channel<String>(4)
        override fun started(callId: String) { started.trySend(callId) }
        override fun tool(callId: String, running: Boolean) { tools.trySend(callId to running) }
        override fun ended(message: String) { ended.trySend(message) }
    }

    /** A relay that answers the handshake with [onOpen] and hands every phone frame to [messages]. */
    private class Relay(private val onOpen: (WebSocket) -> Unit) {
        val server = MockWebServer()
        val socket = CompletableDeferred<WebSocket>()
        val messages = Channel<JsonObject>(64)

        fun start(response: MockResponse? = null): Relay {
            server.enqueue(response ?: MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    socket.complete(webSocket)
                    onOpen(webSocket)
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    messages.trySend(Json.parseToJsonElement(text).jsonObject)
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                }
            }))
            server.start()
            return this
        }

        suspend fun connect(events: ManagedRealtimeListener, board: String = "任务板"): VolcRealtimeSession =
            VolcRealtimeClient(OkHttpClient(), "unused", connectTimeoutMs = 3_000).connect(
                VolcRealtimeCredentials(),
                VolcRealtimeConfig(
                    systemPrompt = board,
                    speaker = OpenAiCallProtocol.VOICE,
                    model = "qwen3.5-omni-flash-realtime",
                    protocol = CallVoiceProtocol.OPENAI_REALTIME,
                    managed = ManagedRealtimeEndpoint(server.url("/v1/realtime"), "test-token", RealtimeCallTools.specs(), events),
                ),
            )
    }

    private fun JsonObject.type() = getValue("type").jsonPrimitive.content

    @Test fun opensOurRelayWithTheDeviceTokenAt16kHzAndRunsThePhoneToolsAndServerEvents() = runBlocking {
        val relay = Relay {
            it.send("""{"type":"session.created","session":{"type":"realtime"}}""")
            it.send("""{"type":"superline.call.started","call_id":"rtc_0123abcd","model":"qwen3.5-omni-flash-realtime"}""")
        }.start()
        val events = Events()
        try {
            withTimeout(8_000) {
                val connecting = async(Dispatchers.IO) { relay.connect(events) }
                val peer = relay.socket.await()
                val update = relay.messages.receive()
                assertEquals("session.update", update.type())
                val settings = update.getValue("session").jsonObject
                // Only the phone's context: the server adds the persona.
                assertEquals("任务板", settings.getValue("instructions").jsonPrimitive.content)
                val audio = settings.getValue("audio").jsonObject
                assertEquals("16000", audio.getValue("input").jsonObject.getValue("format").jsonObject.getValue("rate").jsonPrimitive.content)
                assertEquals("24000", audio.getValue("output").jsonObject.getValue("format").jsonObject.getValue("rate").jsonPrimitive.content)
                assertEquals(listOf("delegate_task", "revise_task", "cancel_task", "answer_task"),
                    settings.getValue("tools").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
                assertEquals("rtc_0123abcd", events.started.receive())
                // Not ready before the server says so.
                assertFalse(connecting.isCompleted)
                peer.send("""{"type":"session.updated","session":{"type":"realtime"}}""")
                val session = connecting.await()
                val handshake = relay.server.takeRequest(1, TimeUnit.SECONDS)!!
                assertEquals("/v1/realtime", handshake.path)
                assertEquals("Bearer test-token", handshake.getHeader("Authorization"))
                assertEquals(com.wangzan101.mika.BuildConfig.VERSION_CODE.toString(), handshake.getHeader("X-SuperLine-Build"))
                assertEquals(setOf("delegate_task", "revise_task", "cancel_task", "answer_task"), session.clientToolNames)

                // 16 kHz goes out as captured: 640 bytes are 640 bytes.
                assertTrue(session.sendPcm16(ByteArray(640)))
                val append = relay.messages.receive()
                assertEquals("input_audio_buffer.append", append.type())
                assertEquals(640, Base64.getDecoder().decode(append.getValue("audio").jsonPrimitive.content).size)

                // A server tool's running note; then the person cuts in, then a phone tool (named like a desk tool).
                peer.send("""{"type":"superline.tool","call_id":"srv_1","name":"ledger_add","state":"running"}""")
                assertEquals("srv_1" to true, events.tools.receive())
                val observed = Channel<VolcRealtimeEvent>(32)
                val collector = launch { session.events.collect { observed.send(it) } }
                peer.send("""{"type":"input_audio_buffer.speech_started","item_id":"u1","audio_start_ms":10}""")
                assertEquals(VolcRealtimeEvent.UserSpeaking, observed.receive())
                peer.send("""{"type":"response.done","response":{"id":"r2","object":"realtime.response","status":"completed","output":[{"type":"function_call","call_id":"call_1","name":"answer_task","arguments":"{\"task_id\":\"t1\",\"request_id\":\"q1\"}"}]}}""")
                val call = observed.receive() as VolcRealtimeEvent.FunctionCall
                assertEquals("answer_task", call.name)
                assertEquals("q1", call.arguments.getValue("request_id").jsonPrimitive.content)
                assertTrue(session.sendToolResult("call_1", buildJsonObject { put("result", "原话已交给正在等待回答的任务。") }))
                val output = relay.messages.receive()
                assertEquals("conversation.item.create", output.type())
                assertEquals("function_call_output", output.getValue("item").jsonObject.getValue("type").jsonPrimitive.content)
                assertEquals("call_1", output.getValue("item").jsonObject.getValue("call_id").jsonPrimitive.content)
                assertEquals("response.create", relay.messages.receive().type())
                // Answered once only.
                assertFalse(session.sendToolResult("call_1", buildJsonObject { put("result", "again") }))

                // Typed words are the person's own turn.
                assertTrue(session.sendUserText("改到下午三点"))
                val typed = relay.messages.receive()
                assertEquals("user", typed.getValue("item").jsonObject.getValue("role").jsonPrimitive.content)
                assertEquals("response.create", relay.messages.receive().type())

                // The server's plain line when it ends the call.
                peer.send("""{"type":"superline.call.ended","reason":"limit","message":"这次通话时间到了，要接着说可以再打过来。"}""")
                assertEquals("这次通话时间到了，要接着说可以再打过来。", events.ended.receive())
                collector.cancel()
                session.close()
            }
        } finally {
            relay.server.shutdown()
        }
    }

    @Test fun anyFailureBeforeTheSessionIsReadyThrowsSoTheOrdinaryCallOpens() = runBlocking {
        // The server cannot serve the call: an error and close 4503 after the phone's update.
        val refused = Relay {
            it.send("""{"type":"session.created","session":{}}""")
        }.start()
        try {
            withTimeout(8_000) {
                val connecting = async(Dispatchers.IO) { runCatching { refused.connect(Events()) } }
                val peer = refused.socket.await()
                assertEquals("session.update", refused.messages.receive().type())
                peer.send("""{"type":"error","error":{"type":"server_error","code":"realtime_unavailable","message":"通话暂时用不了，过一会儿再试。"}}""")
                peer.close(4503, null)
                val error = connecting.await().exceptionOrNull()
                assertTrue("expected a realtime failure, got $error", error is VolcRealtimeException)
            }
        } finally {
            refused.server.shutdown()
        }
        // An unknown device token: the handshake is refused.
        val forbidden = Relay {}.start(MockResponse().setResponseCode(403))
        try {
            withTimeout(8_000) {
                val error = runCatching { forbidden.connect(Events()) }.exceptionOrNull()
                assertEquals(VolcRealtimeException.Kind.AUTH, (error as VolcRealtimeException).kind)
            }
        } finally {
            forbidden.server.shutdown()
        }
        // Closed with 4503 and nothing else (busy, budget): still a failure before ready.
        val closed = Relay {
            it.send("""{"type":"session.created","session":{}}""")
            it.close(4503, null)
        }.start()
        try {
            withTimeout(8_000) {
                val error = runCatching { closed.connect(Events()) }.exceptionOrNull()
                assertTrue("expected a realtime failure, got $error", error is VolcRealtimeException)
            }
        } finally {
            closed.server.shutdown()
        }
    }

    @Test fun anErrorAfterTheSessionIsReadyEndsTheCallWithTheServersLine() = runBlocking {
        val relay = Relay {
            it.send("""{"type":"session.created","session":{}}""")
        }.start()
        try {
            withTimeout(8_000) {
                val connecting = async(Dispatchers.IO) { relay.connect(Events(), board = "") }
                val peer = relay.socket.await()
                relay.messages.receive()
                peer.send("""{"type":"session.updated","session":{}}""")
                val session = connecting.await()
                val observed = Channel<VolcRealtimeEvent>(8)
                val collector = launch { session.events.collect { observed.send(it) } }
                peer.send("""{"type":"error","error":{"type":"server_error","code":"upstream_closed","message":"通话断了，再打一次试试。"}}""")
                val failed = observed.receive() as VolcRealtimeEvent.Failed
                assertEquals("通话断了，再打一次试试。", failed.error.line)
                collector.cancel()
            }
        } finally {
            relay.server.shutdown()
        }
    }

    @Test fun aStockOpenAiSessionIsUnchanged() {
        val stock = Json.parseToJsonElement(OpenAiCallProtocol.configure(
            VolcRealtimeConfig("hello", "marin", "gpt-realtime", protocol = CallVoiceProtocol.OPENAI_REALTIME),
        )).jsonObject.getValue("session").jsonObject
        assertEquals("24000", stock.getValue("audio").jsonObject.getValue("input").jsonObject.getValue("format").jsonObject.getValue("rate").jsonPrimitive.content)
        assertNull(stock["tools"])
    }
}
