package com.superline.app.voice

import com.superline.app.bootstrap.BootstrapConfig
import com.superline.app.bootstrap.ManagedVoice
import com.superline.app.bootstrap.BootstrapCoordinator
import com.superline.app.bootstrap.BootstrapRecord
import com.superline.app.bootstrap.BootstrapSettings
import com.superline.app.bootstrap.BootstrapState
import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.bootstrap
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.app.net.SuperlineClient
import com.wangzan101.mika.settings.FeatureFlagsCapsuleTest.MemoryPrefs
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.LiveAsrTransport
import com.wangzan101.mika.voice.LiveSpeech
import com.wangzan101.mika.voice.SpeechChoice
import com.wangzan101.mika.voice.SpeechEngineSpec
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.SpeechResolver
import com.wangzan101.mika.voice.SpeechSettings
import com.wangzan101.mika.voice.StreamingRecorder
import com.wangzan101.mika.voice.SystemCapability
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanyVoiceTest {
    private class Recorder(initial: ShortArray = ShortArray(1_600), private val tail: ShortArray = shortArrayOf()) : StreamingRecorder {
        private val queue = Channel<ShortArray>(Channel.UNLIMITED)
        override val chunks: ReceiveChannel<ShortArray> = queue
        override val level = MutableStateFlow(0f)
        init { if (initial.isNotEmpty()) queue.trySend(initial).getOrThrow() }
        override fun start() = true
        override fun stop(): ShortArray {
            if (tail.isNotEmpty()) queue.trySend(tail)
            queue.close()
            return shortArrayOf()
        }
        override fun cancel() { queue.cancel() }
        fun capture(samples: ShortArray) { queue.trySend(samples).getOrThrow() }
    }

    private sealed interface Frame {
        data class Text(val text: String) : Frame
        data class Pcm(val bytes: ByteString) : Frame
        data class Closing(val code: Int) : Frame
        data object Disconnected : Frame
    }

    private class Peer(server: MockWebServer) : WebSocketListener() {
        private val frames = Channel<Frame>(Channel.UNLIMITED)
        private lateinit var socket: WebSocket

        init { server.enqueue(MockResponse().withWebSocketUpgrade(this)) }

        override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket }
        override fun onMessage(webSocket: WebSocket, text: String) { frames.trySend(Frame.Text(text)) }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) { frames.trySend(Frame.Pcm(bytes)) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            frames.trySend(Frame.Closing(code))
            webSocket.close(code, reason)
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { frames.trySend(Frame.Disconnected) }

        suspend fun frame(): Frame = withTimeout(3_000) { frames.receive() }
        suspend fun expectSilence() { assertNull(withTimeoutOrNull(120) { frames.receive() }) }
        suspend fun expectStart() = assertEquals(Frame.Text(START), frame())
        suspend fun expectStop() = assertEquals(Frame.Text("""{"type":"stop"}"""), frame())
        suspend fun expectPacket(size: Int = 3_200) = assertEquals(size, (frame() as Frame.Pcm).bytes.size)

        fun send(type: String, text: String? = null, status: String? = null, id: String = "current", sentenceEnd: Boolean = false) {
            val event = mutableMapOf("type" to JsonPrimitive(type), "session_id" to JsonPrimitive(id))
            if (text != null) event["text"] = JsonPrimitive(text)
            if (status != null) event["status"] = JsonPrimitive(status)
            if (sentenceEnd) event["sentence_end"] = JsonPrimitive(true)
            assertTrue(socket.send(JsonObject(event).toString()))
        }
        fun recording(id: String = "current") = send("status", status = "recording", id = id)
        fun disconnect(reason: String = "connection lost") { assertTrue(socket.close(1001, reason)) }
    }

    private class Harness(val server: MockWebServer, val scope: CoroutineScope) : AutoCloseable {
        private val client = OkHttpClient()
        private val sessions = mutableListOf<LiveSpeech>()
        val url = server.loopbackUrl("/inputbase/voice-input/realtime").toString().replaceFirst("http", "ws")

        fun start(
            recorder: Recorder = Recorder(),
            timeoutMs: Long = 2_000,
            address: String = url,
            connectTimeoutMs: Long = 3_000,
        ): LiveSpeech {
            val protocol = CompanyVoiceProtocol(timeoutMs)
            return LiveSpeech(
                recorder, protocol, { LiveAsrTransport(client).connect(address) }, connectTimeoutMs = connectTimeoutMs,
            ).also { sessions += it }
        }

        fun events(session: LiveSpeech) = session.events.filter { it !is SpeechEvent.Level }.produceIn(scope)

        override fun close() {
            sessions.forEach { it.abandon() }
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            server.shutdown()
        }
    }

    private fun withServer(test: suspend Harness.() -> Unit) = runBlocking<Unit> {
        Harness(localServer(), this).use { it.test() }
    }

    private suspend fun ReceiveChannel<SpeechEvent>.next() = withTimeout(3_000) { receive() }
    private suspend fun ReceiveChannel<SpeechEvent>.expectEnd() =
        assertTrue(withTimeout(3_000) { receiveCatching().isClosed })

    @Test fun installationCredentialsStayOnTheTlsApiOrigin() {
        val base = "https://app.test"
        val path = "/inputbase/voice-input/realtime"
        assertEquals("Bearer fixture", CompanyVoiceConfig.installationHeaders("wss://app.test$path", base) { "fixture" }["Authorization"])
        listOf("wss://other.test$path", "wss://app.test:8443$path", "ws://app.test$path", "wss://app.test/other").forEach {
            assertTrue(CompanyVoiceConfig.installationHeaders(it, base) { error("credential accessed") }.isEmpty())
        }
    }

    @Test fun socketUsesBootstrapUrlWithoutCredentials() = withServer {
        val voice = JsonObject(mapOf("realtime_url" to JsonPrimitive(url), "finish_timeout_s" to JsonPrimitive(12)))
        val body = Json.parseToJsonElement(server.bootstrap()).jsonObject
        val settings = object : BootstrapSettings {
            var record: BootstrapRecord? = null
            override fun load() = record
            override fun matches(config: BootstrapConfig) = config == record?.config
            override fun install(config: BootstrapConfig, previous: BootstrapConfig?) = Unit
            override fun save(record: BootstrapRecord) { this.record = record }
            override fun shouldRefresh(record: BootstrapRecord) = record.config.voice == null
        }
        val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
        server.enqueue(MockResponse().setBody(body.toString()))
        assertTrue(BootstrapCoordinator(client, settings, SCOPE).ensureReady() is BootstrapState.Ready)
        assertEquals("/app/v1/bootstrap", server.takeRequest(3, TimeUnit.SECONDS)?.path)
        assertNull(CompanyVoiceConfig.from(settings.record?.config?.voice))

        server.enqueue(MockResponse().setBody(JsonObject(body + mapOf("version" to JsonPrimitive(2), "voice" to voice)).toString()))
        assertTrue(BootstrapCoordinator(client, settings, SCOPE).ensureReady() is BootstrapState.Ready)
        assertEquals("/app/v1/bootstrap", server.takeRequest(3, TimeUnit.SECONDS)?.path)
        val config = checkNotNull(CompanyVoiceConfig.from(settings.record?.config?.voice))
        assertEquals(url, config.url)
        assertEquals(12_000L, config.finishTimeoutMs)
        assertTrue(BootstrapCoordinator(client, settings, SCOPE).ensureReady() is BootstrapState.Ready)
        assertEquals(2, server.requestCount)

        val peer = Peer(server)
        val session = start(address = config.url)
        peer.expectStart()
        val request = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        assertEquals("/inputbase/voice-input/realtime", request.path)
        assertEquals("127.0.0.1:${server.port}", request.getHeader("Host"))
        assertNull(request.getHeader("Authorization"))
        session.abandon()
        assertEquals(Frame.Disconnected, peer.frame())
    }

    @Test fun missingInvalidOrLegacyAddressNeverSelectsAnotherEngine() {
        for (url in listOf(
            "", "https://example.com/inputbase/voice-input/realtime", "ws://43.248.117.129:8454/inputbase/voice-input/realtime",
            "ws://STAIC.EVIMED.COM.:8454/inputbase/voice-input/realtime", "ws://name:secret@example.com/inputbase/voice-input/realtime",
            "ws://example.com/inputbase/voice-input/realtime?secret=one", "ws://example.com/inputbase/voice-input/realtime?",
            "ws://example.com/custom/realtime", "ws://example.com/inputbase/voice-input/%72ealtime",
        )) {
            assertNull(CompanyVoiceConfig.from(ManagedVoice(realtimeUrl = url)))
        }
        assertNull(CompanyVoiceConfig.from(null))
        assertNull(CompanyVoiceConfig.from(ManagedVoice(realtimeUrl = "ws://example.com/inputbase/voice-input/realtime")))
        assertEquals(30_000L, CompanyVoiceConfig.from(ManagedVoice(realtimeUrl = "wss://example.com/inputbase/voice-input/realtime"))?.finishTimeoutMs)
        assertEquals(
            SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.CompanyNotConfigured),
            SpeechResolver.resolve(SpeechChoice.Company, SystemCapability(available = true, onDevice = true), emptyList()),
        )
    }

    @Test fun diagnosticsKeepEventsAndCodesWithoutPeerFreeText() = withServer {
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val debug: (String) -> Unit = { logs.add(it) }
        val protocol = CompanyVoiceProtocol(debug = debug)
        val sessionId = "00000000-0000-0000-0000-000000000001"
        protocol.read("""{"type":"session.created","session_id":"$sessionId"}""")
        protocol.read("""{"type":"status","status":"private text","session_id":"do not log"}""")
        protocol.read("""{"type":"unexpected value","text":"patient note"}""")
        val peer = Peer(server)
        val socket = LiveAsrTransport().connect(url, debug = debug)
        socket.sendText(START)
        peer.expectStart()
        peer.disconnect("private peer reason")
        withTimeout(3_000) { socket.incoming.receiveCatching() }
        socket.close()
        assertTrue(logs.any { "session.created" in it && sessionId in it })
        assertTrue(logs.any { "peer closing code=1001" in it })
        for (privateText in listOf("private text", "do not log", "unexpected value", "patient note", "private peer reason", url)) {
            assertFalse(logs.any { privateText in it })
        }
    }

    @Test fun managedDefaultSurvivesLegacyAutoAndPreservesExplicitEngineChoices() {
        val prefs = MemoryPrefs()
        SpeechSettings(prefs).set(SpeechChoice.Auto)
        fun managed() = SpeechSettings(prefs, defaultChoice = SpeechChoice.Company)
        assertEquals(SpeechChoice.Company, managed().choice.value)
        managed().set(SpeechChoice.System)
        assertEquals(SpeechChoice.System, managed().choice.value)
        managed().set(SpeechChoice.Company)
        assertEquals(SpeechChoice.Company, managed().choice.value)
        assertEquals(SpeechChoice.Auto, SpeechSettings(MemoryPrefs()).choice.value)
    }

    @Test fun noRecordingTimesOutWithoutSendingAudioOrStop() = withServer {
        val peer = Peer(server)
        val session = start(connectTimeoutMs = 1_000)
        val updates = events(session)
        peer.expectStart()
        peer.send("session.created")
        session.release()
        assertEquals(SpeechEvent.Converting, updates.next())
        assertEquals(SpeechEvent.Failed(SpeechFailure.Incomplete), updates.next())
        assertEquals(Frame.Disconnected, peer.frame())
        updates.expectEnd()
    }

    @Test fun waitsForRecordingBeforeSendingAnyAudio() = withServer {
        val peer = Peer(server)
        val session = start()
        peer.expectStart()
        peer.send("session.created")
        peer.send("status", status = "connecting")
        peer.expectSilence()
        peer.recording()
        peer.expectPacket()
        session.release()
        peer.expectStop()
        peer.send("insert.done", "你好")
        assertEquals(Frame.Closing(1000), peer.frame())
    }

    @Test fun ordinarySpeechStreamsButOnlyDoneCompletes() = withServer {
        val peer = Peer(server)
        val session = start()
        val events = events(session)
        peer.expectStart()
        peer.recording()
        peer.expectPacket()
        peer.send("insert.delta", "今")
        assertEquals(SpeechEvent.Partial("", "今"), events.next())
        session.release()
        peer.expectStop()
        peer.send("transcript.final", "今天")
        assertEquals(SpeechEvent.Converting, events.next())
        assertEquals(SpeechEvent.Partial("", "今天"), events.next())
        assertNull(withTimeoutOrNull(120) { events.receive() })
        peer.send("insert.done", "今天有空吗？")
        assertEquals(SpeechEvent.Final("今天有空吗？", verbatim = true), events.next())
        events.expectEnd()
    }

    @Test fun fullTextAndReplacementOverwriteOnlyTheSpokenRange() = withServer {
        val peer = Peer(server)
        val session = start()
        val updates = events(session)
        val draft = VoiceDraft("想了解，麻烦了", 3)
        peer.expectStart()
        peer.recording()
        peer.expectPacket()
        peer.send("insert.delta", "要健面图书管理")
        assertEquals("想了解要健面图书管理，麻烦了", draft.withSpeech((updates.next() as SpeechEvent.Partial).tail))
        peer.send("transcript.partial", "要健面图书管理")
        peer.send("insert.replace", "腰间盘突出管理")
        val corrected = (updates.next() as SpeechEvent.Partial).tail
        assertEquals("想了解腰间盘突出管理，麻烦了", draft.withSpeech(corrected))
        peer.send("insert.replace", "")
        assertEquals("想了解，麻烦了", draft.withSpeech((updates.next() as SpeechEvent.Partial).tail))
        session.release()
        peer.expectStop()
        peer.send("insert.done", corrected)
        assertEquals(SpeechEvent.Converting, updates.next())
        assertEquals("想了解腰间盘突出管理，麻烦了", draft.withSpeech((updates.next() as SpeechEvent.Final).text))
        assertEquals(10, draft.cursorAfter(corrected))
        updates.expectEnd()
    }

    @Test fun quickReleaseSendsLittleEndianPcmAndTailBeforeStopAndWaitsThroughStatuses() = withServer {
        val peer = Peer(server)
        val recorder = Recorder(ShortArray(1_600) { 0x1234 }, shortArrayOf(0x2345, -2))
        val session = start(recorder)
        val events = events(session)
        val hold = HoldToTalk(clock = { 0L })
        hold.press(session)
        hold.release()
        peer.expectStart()
        peer.send("session.created")
        peer.expectSilence()
        peer.recording()
        val pcm = (peer.frame() as Frame.Pcm).bytes
        assertEquals(3_200, pcm.size)
        assertEquals(byteArrayOf(0x34, 0x12).toByteString(), pcm.substring(0, 2))
        assertEquals(Frame.Pcm(byteArrayOf(0x45, 0x23, -2, -1).toByteString()), peer.frame())
        peer.expectStop()
        peer.send("status", status = "processing")
        peer.send("status", status = "completed")
        peer.send("transcript.final", "尾包")
        assertEquals(SpeechEvent.Converting, events.next())
        assertEquals(SpeechEvent.Partial("", "尾包"), events.next())
        peer.expectSilence()
        peer.send("insert.done", "尾包完成")
        assertEquals(SpeechEvent.Final("尾包完成", verbatim = true), events.next())
        assertEquals(Frame.Closing(1000), peer.frame())
        events.expectEnd()
    }

    @Test fun disposingAfterReleaseLeavesTheStoppedSocketOpenUntilDone() = withServer {
        val peer = Peer(server)
        val session = start()
        val events = events(session)
        val hold = HoldToTalk(clock = { 0L })
        hold.press(session)
        peer.expectStart()
        peer.recording()
        peer.expectPacket()
        hold.release()
        peer.expectStop()
        hold.dispose()
        peer.expectSilence()
        peer.send("insert.done", "结束")
        assertEquals(SpeechEvent.Converting, events.next())
        assertEquals(SpeechEvent.Final("结束", verbatim = true), events.next())
        assertEquals(Frame.Closing(1000), peer.frame())
        events.expectEnd()
    }

    @Test fun multipleSentencesKeepCumulativeTextAndServerPunctuation() = withServer {
        val peer = Peer(server)
        val recorder = Recorder()
        val session = start(recorder)
        val events = events(session)
        peer.expectStart()
        peer.recording()
        peer.expectPacket()
        peer.send("insert.delta", "第一句。", sentenceEnd = true)
        assertEquals(SpeechEvent.Partial("", "第一句。"), events.next())
        recorder.capture(ShortArray(1_600))
        peer.expectPacket()
        peer.send("transcript.partial", "第一句。第二句")
        assertEquals(SpeechEvent.Partial("", "第一句。第二句"), events.next())
        session.release()
        peer.expectStop()
        peer.send("insert.done", "第一句。第二句")
        assertEquals(SpeechEvent.Converting, events.next())
        assertEquals(SpeechEvent.Final("第一句。第二句", verbatim = true), events.next())
        events.expectEnd()
    }

    @Test fun onlyExplicitCancellationSendsCancel() = withServer {
        val first = Peer(server)
        val session = start()
        val events = events(session)
        first.expectStart()
        first.send("session.created")
        val hold = HoldToTalk(clock = { 0L })
        hold.press(session)
        hold.armCancel(true)
        hold.release()
        session.cancel()
        assertEquals(Frame.Text("""{"type":"cancel"}"""), first.frame())
        assertEquals(Frame.Closing(1000), first.frame())
        events.expectEnd()

        val second = Peer(server)
        val interrupted = start()
        second.expectStart()
        hold.press(interrupted)
        hold.dispose()
        assertEquals(Frame.Disconnected, second.frame())
    }

    @Test fun disconnectAndFinishTimeoutKeepEditablePreviewWithoutSubmitting() = withServer {
        for (disconnect in listOf(true, false)) {
            val peer = Peer(server)
            val session = start(timeoutMs = 300)
            val updates = events(session)
            val hold = HoldToTalk(clock = { 0L })
            hold.press(session)
            peer.expectStart()
            peer.recording()
            peer.expectPacket()
            hold.aim(cancel = false, send = true)
            hold.release()
            peer.expectStop()
            peer.send("transcript.final", "还在处理")
            assertEquals(SpeechEvent.Converting, updates.next())
            assertEquals(SpeechEvent.Partial("", "还在处理"), updates.next())
            if (disconnect) peer.disconnect()
            val failure = updates.next()
            assertEquals(SpeechEvent.Failed(SpeechFailure.Incomplete, "还在处理"), failure)
            hold.onEvent(failure)
            assertEquals(HoldToTalk.State.Problem(SpeechFailure.Incomplete, "还在处理"), hold.state.value)
            updates.expectEnd()
            assertFalse(peer.frame() is Frame.Text)
        }
    }

    @Test fun wrongSessionAndDuplicateDoneCannotChangeOrResubmitTheResult() = withServer {
        for (id in listOf("first", "second")) {
            val peer = Peer(server)
            val session = start()
            val events = events(session)
            val hold = HoldToTalk(clock = { 0L })
            hold.press(session)
            peer.expectStart()
            peer.send("session.created", id = id)
            peer.recording(id)
            peer.expectPacket()
            peer.send("insert.replace", "迟到的修改", id = "old")
            peer.send("insert.delta", "当前版本", id = id)
            assertEquals(SpeechEvent.Partial("", "当前版本"), events.next())
            hold.aim(cancel = false, send = true)
            hold.release()
            peer.expectStop()
            peer.send("insert.done", "迟到的结果", id = "old")
            peer.send("insert.done", "当前结果", id = id)
            peer.send("insert.done", "重复结果", id = id)
            assertEquals(SpeechEvent.Converting, events.next())
            val final = events.next()
            assertEquals(SpeechEvent.Final("当前结果", verbatim = true), final)
            hold.onEvent(final)
            assertEquals(HoldToTalk.State.Done("当前结果", send = true), hold.state.value)
            hold.reset()
            events.expectEnd()
            assertEquals(HoldToTalk.State.Idle, hold.state.value)
        }
    }

    @Test fun providerErrorFailsWithoutStopCancelOrFinal() = withServer {
        val peer = Peer(server)
        val session = start()
        val events = events(session)
        peer.expectStart()
        peer.recording()
        peer.expectPacket()
        peer.send("error")
        assertEquals(SpeechEvent.Failed(SpeechFailure.ServiceError), events.next())
        events.expectEnd()
        assertEquals(Frame.Disconnected, peer.frame())
    }

    companion object {
        private const val SCOPE = "scope"
        private const val START = """{"type":"start","language":"zh-CN","mode":"chat_input","insert_mode":"stream"}"""
    }
}
