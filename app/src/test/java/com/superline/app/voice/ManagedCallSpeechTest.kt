package com.superline.app.voice

import com.wangzan101.mika.calls.VolcRealtimeEvent
import com.wangzan101.mika.calls.VolcRealtimeException
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskBrain
import com.wangzan101.mika.core.frontdesk.ReplyContext
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.StreamingTtsModel
import com.wangzan101.mika.core.model.TtsAudioPart
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.TtsResponse
import com.wangzan101.mika.voice.Pcm16
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechSession
import com.wangzan101.mika.voice.cascade.CascadeVoiceSession
import com.wangzan101.mika.voice.cascade.CascadeVoiceSession.PcmAudioOut
import com.wangzan101.mika.voice.cascade.FeedRecorder
import com.wangzan101.mika.voice.cascade.tone
import com.wangzan101.mika.voice.model.VoiceErrorCategory
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voicecall.VoiceCallError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedCallSpeechTest {
    /** A server voice whose every request is answered by [answer]; records what it was asked. */
    private class FakeServer(private val answer: (Int) -> Flow<TtsAudioPart>) : StreamingTtsModel {
        val requests = mutableListOf<TtsRequest>()
        override val name = "fake"
        override val capabilities = TtsCapabilities()
        override suspend fun synthesize(request: TtsRequest): TtsResponse = error("the call streams")
        override fun streamAudio(request: TtsRequest): Flow<TtsAudioPart> {
            requests += request
            return answer(requests.size)
        }
    }

    private fun pcm(bytes: Int) = TtsAudioPart.Pcm(ByteArray(bytes), 24_000, 1)
    private val phoneAudio = PcmAudioOut(ByteArray(320), 16_000)

    private suspend fun ManagedCallSpeech.outcome(text: String): Result<List<PcmAudioOut>> = runCatching { speak(text).toList() }

    @Test fun `the managed build speaks with the server voice and the upstream build keeps its own`() = runBlocking {
        val server = FakeServer { flowOf(pcm(480), pcm(480)) }
        assertNull(ManagedCallSpeech.select(managed = false, server = server, fallback = { phoneAudio }))

        val speaker = ManagedCallSpeech.select(managed = true, server = server, fallback = { phoneAudio })!!
        val audio = speaker("你好。").toList()
        assertEquals(listOf(480, 480), audio.map { it.pcm.size })
        assertTrue(audio.all { it.sampleRate == 24_000 })
        val request = server.requests.single()
        assertEquals("你好。", request.text)
        assertEquals("stella", request.voice)
        assertEquals("pcm", request.format)
        assertNull(request.speed)
    }

    @Test fun `a server failure before any audio is said by the phone's voice`() = runBlocking {
        val server = FakeServer { flow { throw ModelError.Server(502) } }
        var phoneCalls = 0
        val speech = ManagedCallSpeech(server, fallback = { phoneCalls++; phoneAudio })
        assertEquals(listOf(phoneAudio), speech.speak("你好。").toList())
        assertEquals(1, phoneCalls)
    }

    @Test fun `a piece that already sounded is not said again in the phone's voice`() = runBlocking {
        val server = FakeServer { flow { emit(pcm(480)); throw ModelError.Server(502) } }
        var phoneCalls = 0
        val delivered = mutableListOf<PcmAudioOut>()
        val result = runCatching { ManagedCallSpeech(server, fallback = { phoneCalls++; phoneAudio }).speak("你好。").collect { delivered += it } }
        assertTrue(result.exceptionOrNull() is ModelError.Server)
        // The failure may overtake audio still waiting in the playback buffer, so the chunk is heard or dropped; what
        // must hold is that the piece is not said a second time in the phone's voice.
        assertTrue(delivered.size <= 1 && delivered.all { it.pcm.size == 480 })
        assertEquals(0, phoneCalls)
    }

    @Test fun `without a phone voice a failure surfaces and the third silent piece in a row ends the call`() = runBlocking {
        val speech = ManagedCallSpeech(FakeServer { flow { throw ModelError.Server(502) } }, fallback = null)
        val categories = (1..3).map { VoiceModelError.from(speech.outcome("你好。").exceptionOrNull()!!).category }
        // The first two count toward the call's own failures; the third ends the call at once (UNSUPPORTED).
        assertEquals(listOf(VoiceErrorCategory.PROTOCOL_ERROR, VoiceErrorCategory.PROTOCOL_ERROR, VoiceErrorCategory.UNSUPPORTED), categories)
    }

    @Test fun `a failing phone voice counts as a silent piece too`() = runBlocking {
        val speech = ManagedCallSpeech(FakeServer { flow { throw ModelError.Server(504) } }, fallback = {
            throw VoiceModelError.Protocol(VoiceErrorCategory.SYSTEM_UNAVAILABLE, "no Chinese voice data")
        })
        val categories = (1..3).map { VoiceModelError.from(speech.outcome("你好。").exceptionOrNull()!!).category }
        assertEquals(listOf(VoiceErrorCategory.SYSTEM_UNAVAILABLE, VoiceErrorCategory.SYSTEM_UNAVAILABLE, VoiceErrorCategory.UNSUPPORTED), categories)
    }

    @Test fun `a piece with sound starts the silent count again`() = runBlocking {
        val speech = ManagedCallSpeech(FakeServer { n -> if (n == 3) flowOf(pcm(480)) else flow { throw ModelError.Server(502) } }, fallback = null)
        val results = (1..5).map { speech.outcome("你好。") }
        assertTrue(results[2].isSuccess)
        val categories = results.filter { it.isFailure }.map { VoiceModelError.from(it.exceptionOrNull()!!).category }
        assertEquals(List(4) { VoiceErrorCategory.PROTOCOL_ERROR }, categories)
    }

    @Test fun `with neither a server voice nor a phone voice the first piece ends the call`() = runBlocking {
        val error = ManagedCallSpeech(server = null, fallback = null).outcome("你好。").exceptionOrNull()!!
        assertEquals(VoiceErrorCategory.UNSUPPORTED, VoiceModelError.from(error).category)
    }

    @Test fun `stereo speech is mixed down to mono`() {
        val stereo = Pcm16.toBytes(shortArrayOf(100, 300, -200, -400))
        val mono = ManagedCallSpeech.toPcm(TtsAudioPart.Pcm(stereo, 24_000, 2))
        assertEquals(listOf<Short>(200, -300), Pcm16.toSamples(mono.pcm).toList())
        assertEquals(24_000, mono.sampleRate)
    }

    @Test fun `the managed call reads its setup failures plainly and leaves the other lines alone`() {
        assertEquals("通话暂时用不了，过一会儿再试。", managedCallErrorText(VoiceCallError.Auth, managed = true))
        assertNull(managedCallErrorText(VoiceCallError.Auth, managed = false))
        VoiceCallError.entries.filter { it != VoiceCallError.Auth }.forEach { assertNull(managedCallErrorText(it, managed = true)) }
        assertEquals("通话暂时用不了，过一会儿再试。", com.wangzan101.mika.voicecall.voiceCallErrorText(VoiceCallError.Auth, managed = true))
    }

    @Test fun `the call button does not need the phone's speech engine`() {
        assertTrue(managedCallAvailable(managed = true, personalCall = true, voiceBlock = true))
        assertFalse(managedCallAvailable(managed = true, personalCall = false, voiceBlock = true))
        assertFalse(managedCallAvailable(managed = true, personalCall = true, voiceBlock = false))
        assertFalse(managedCallAvailable(managed = false, personalCall = true, voiceBlock = true))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ManagedCallSessionTest {
    /** Hears every utterance as [text]. */
    private class Listen(private val text: String) : (FeedRecorder) -> SpeechSession {
        override fun invoke(feed: FeedRecorder): SpeechSession {
            feed.start()
            return object : SpeechSession {
                val out = Channel<SpeechEvent>(Channel.UNLIMITED)
                override val events: Flow<SpeechEvent> = out.receiveAsFlow()
                override val live = false
                override fun release() {
                    feed.stop()
                    out.trySend(SpeechEvent.Final(text))
                    out.close()
                }
                override fun cancel() { feed.cancel(); out.close() }
            }
        }
    }

    /** Answers every utterance with one short sentence: one piece per reply. */
    private object ShortReplies : DeskBrain {
        override suspend fun reply(userText: String, ctx: ReplyContext) = ctx.say("好的。")
        override suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext) = Unit
        override suspend fun notice(text: String, ctx: ReplyContext) = ctx.say(text)
        override fun remember(assistantText: String) = Unit
        override fun seed(prior: List<Turn>) = Unit
    }

    private fun TestScope.call(speaker: (String) -> Flow<PcmAudioOut>): Pair<CascadeVoiceSession, MutableList<VolcRealtimeEvent>> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = CascadeVoiceSession(
            brain = ShortReplies,
            listen = Listen("我今天有点咳嗽"),
            speak = { error("a streaming speaker is used") },
            silenceMs = 500,
            bargeIn = true,
            dispatcher = dispatcher,
            clock = { testScheduler.currentTime },
            speakStream = speaker,
        )
        val events = mutableListOf<VolcRealtimeEvent>()
        launch(dispatcher) { session.events.collect { events += it } }
        return session to events
    }

    private fun CascadeVoiceSession.talk(ms: Int = 400, silenceMs: Int = 700) {
        val pcm = Pcm16.toBytes(tone(ms)) + ByteArray(16 * 2 * silenceMs)
        pcm.toList().chunked(640).forEach { sendPcm16(it.toByteArray()) }
    }

    @Test fun `streamed audio is played chunk by chunk and the words are shown once`() = runTest {
        val half = PcmAudioOut(ByteArray(24_000), 24_000) // half a second at 24 kHz, 16-bit
        val (session, events) = call { flowOf(half, half) }
        session.talk()
        advanceUntilIdle()
        assertEquals(listOf("好的。"), events.filterIsInstance<VolcRealtimeEvent.AssistantTranscript>().map { it.delta })
        assertEquals(2 * 24_000, events.filterIsInstance<VolcRealtimeEvent.Audio>().sumOf { it.pcm.size })
        assertEquals(1, events.count { it is VolcRealtimeEvent.AssistantAudioStarted })
        assertEquals(1, events.count { it is VolcRealtimeEvent.AssistantAudioEnded })
        session.close()
    }

    @Test fun `a dead server voice ends the call even though every utterance is heard`() = runTest {
        val outage = ManagedCallSpeech(
            server = object : StreamingTtsModel {
                override val name = "down"
                override val capabilities = TtsCapabilities()
                override suspend fun synthesize(request: TtsRequest): TtsResponse = error("the call streams")
                override fun streamAudio(request: TtsRequest): Flow<TtsAudioPart> = flow { throw ModelError.Server(502) }
            },
            fallback = null,
        )
        val (session, events) = call(outage::speak)
        repeat(2) {
            session.talk()
            advanceUntilIdle()
        }
        // Each heard utterance resets the call's own failure count, so it alone would never end this call.
        assertTrue(events.none { it is VolcRealtimeEvent.Failed })
        session.talk()
        advanceUntilIdle()
        val failed = events.filterIsInstance<VolcRealtimeEvent.Failed>().single()
        assertEquals(VolcRealtimeException.Kind.AUTH, failed.error.kind)
        assertTrue(events.none { it is VolcRealtimeEvent.Audio })
        session.close()
    }
}
