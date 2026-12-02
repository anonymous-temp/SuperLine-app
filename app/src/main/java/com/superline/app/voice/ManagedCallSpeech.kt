package com.superline.app.voice

import android.content.Context
import com.wangzan101.mika.core.model.StreamingTtsModel
import com.wangzan101.mika.core.model.TtsAudioPart
import com.wangzan101.mika.core.model.TtsError
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.voice.AndroidSystemTtsEngine
import com.wangzan101.mika.voice.Pcm16
import com.wangzan101.mika.voice.SystemTtsDiscovery
import com.wangzan101.mika.voice.SystemTtsModel
import com.wangzan101.mika.voice.cascade.CascadeVoiceSession.PcmAudioOut
import com.wangzan101.mika.voice.model.VoiceErrorCategory
import com.wangzan101.mika.voice.model.VoiceModelError
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/** One reply piece in, its audio out as it arrives: what the call's speaker is. */
internal typealias CallSpeaker = (String) -> Flow<PcmAudioOut>

/**
 * The managed call's voice. Each reply piece is streamed from the server's speech relay ([server]) and played as it
 * arrives. When the server fails before any audio of a piece arrived, the phone's own speech engine says that piece
 * ([fallback], null when the phone has none); a piece that already started is not said again in another voice.
 *
 * Pieces that make no sound in a row end the call at the [MAX_SILENT_PIECES]th. The call's own failure count is reset
 * by every recognized utterance, so with short replies an outage would otherwise leave a call open that never speaks.
 * Nothing of the text is logged.
 */
internal class ManagedCallSpeech(
    private val server: StreamingTtsModel?,
    private val fallback: (suspend (String) -> PcmAudioOut)?,
    private val voice: String = DEFAULT_VOICE,
    private val log: (String) -> Unit = {},
) {
    private val silent = AtomicInteger(0)

    fun speak(text: String): Flow<PcmAudioOut> = flow {
        var delivered = false
        emitAll(
            serverAudio(text).onEach { delivered = true }.catch { error ->
                if (error is CancellationException || delivered) throw error
                val backup = fallback ?: throw error
                log("server speech failed (${VoiceModelError.from(error).category}); the phone's voice says this piece")
                emit(backup(text))
            },
        )
    }.onEach { silent.set(0) }.catch { error ->
        if (error is CancellationException) throw error
        if (silent.incrementAndGet() >= MAX_SILENT_PIECES) {
            // The call cannot speak: the session ends a call on UNSUPPORTED at once, and the managed call shows its
            // plain "try again later" line for it (voiceCallErrorText).
            throw VoiceModelError.Protocol(VoiceErrorCategory.UNSUPPORTED, "Speech failed for $MAX_SILENT_PIECES pieces in a row", error)
        }
        throw error
    }.buffer(Channel.UNLIMITED) // network reads are not held back by playback pacing

    private fun serverAudio(text: String): Flow<PcmAudioOut> {
        val model = server ?: return flow<PcmAudioOut> { throw TtsError.Unsupported("no server voice") }
        return model.streamAudio(TtsRequest(text, voice = voice, format = "pcm")).map { toPcm(it) }
    }

    companion object {
        const val DEFAULT_VOICE = "stella"
        const val MAX_SILENT_PIECES = 3

        /** The call's speaker: the server's voice in the managed build; null (the call keeps its own voice) otherwise. */
        fun select(managed: Boolean, server: StreamingTtsModel?, fallback: (suspend (String) -> PcmAudioOut)?, log: (String) -> Unit = {}): CallSpeaker? =
            if (managed) ManagedCallSpeech(server, fallback, log = log)::speak else null

        /** Built once per call connection: whether the phone has a speech engine to fall back on is checked here. */
        suspend fun forCall(context: Context, managed: Boolean, server: () -> StreamingTtsModel?): CallSpeaker? {
            if (!managed) return null
            val hasPhoneVoice = SystemTtsDiscovery.engines(context).isNotEmpty()
            return select(true, server(), systemVoice(context).takeIf { hasPhoneVoice }) { android.util.Log.w("SuperlineVoice", it) }
        }

        private fun systemVoice(context: Context): suspend (String) -> PcmAudioOut {
            val tts = SystemTtsModel(
                context = context,
                engineFactory = { AndroidSystemTtsEngine(it) },
                resolvedLanguage = { AppLanguage.resolved(context) },
                outputDir = { File(context.cacheDir, "voice") },
            )
            return { text -> wavToPcm(tts.synthesize(TtsRequest(text, format = "wav")).bytes) }
        }

        internal fun toPcm(part: TtsAudioPart): PcmAudioOut = when (part) {
            is TtsAudioPart.Pcm -> PcmAudioOut(
                if (part.channels <= 1) part.bytes else Pcm16.toBytes(Pcm16.downmix(Pcm16.toSamples(part.bytes), part.channels)),
                part.sampleRate,
            )
            is TtsAudioPart.Complete -> wavToPcm(part.response.bytes)
        }

        private fun wavToPcm(bytes: ByteArray): PcmAudioOut {
            val wav = Pcm16.parseWav(bytes) ?: throw TtsError.BadAudio("speech is not WAV audio")
            return PcmAudioOut(Pcm16.toBytes(wav.samples), wav.sampleRate)
        }
    }
}
