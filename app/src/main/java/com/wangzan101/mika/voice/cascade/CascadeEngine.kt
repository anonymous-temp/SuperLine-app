package com.wangzan101.mika.voice.cascade

import android.content.Context
import android.util.Log
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskBackground
import com.wangzan101.mika.core.frontdesk.DeskBrain
import com.wangzan101.mika.core.frontdesk.LlmBrain
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.usage.ConversationMeter
import com.wangzan101.mika.frontdesk.deskModel
import com.wangzan101.mika.settings.VoiceSettings
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.voice.AndroidSystemTtsEngine
import com.wangzan101.mika.voice.Pcm16
import com.wangzan101.mika.voice.SystemTtsModel
import java.io.File
import com.wangzan101.mika.voice.SpeechSession
import com.wangzan101.mika.voice.StreamingRecorder
import com.wangzan101.mika.voice.model.CallEngine
import com.wangzan101.mika.voice.model.SttSelection
import com.wangzan101.mika.voice.model.SttSelectionController
import com.wangzan101.mika.voice.model.VoiceErrorCategory
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.model.VoiceModelRef
import com.wangzan101.mika.voice.model.VoiceSelections
import com.wangzan101.mika.voice.model.adapters.SttHooks
import com.wangzan101.mika.voice.ondevice.OnDeviceCatalog

/** Which call is asking: the in-app voice call or an AI phone call (which may have its own models). */
enum class CallUse { InApp, Phone }

/** Why a standard call cannot start; each one has a settings page that fixes it. */
enum class StandardBlocker { NoListenModel, ListenNotConfigured, NoSpeakModel, SpeakNotConfigured, NoThinkModel }

/**
 * Builds standard (listen → think → speak) calls from the voice selections. Device speech recognition cannot hear
 * a call's audio, so listening always uses a service model.
 */
class CascadeEngine(private val context: Context, private val environment: VoiceModelEnvironment = VoiceModelEnvironment.get(context)) {
    private val selections: VoiceSelections get() = environment.catalog.state.value.selections

    fun engine(use: CallUse): CallEngine = when (use) {
        CallUse.InApp -> selections.resolvedEngine
        CallUse.Phone -> selections.resolvedCallEngine
    }

    /**
     * 通话听写用哪个模型。手机自带识别听不到通话的声音;本机语音包第一版也不用(出字太慢,
     * 比如 Whisper 5 秒语音要 4 秒左右),只有它们时得到 [StandardBlocker.NoListenModel]。
     */
    fun listenRef(use: CallUse): VoiceModelRef? {
        val shared = (selections.stt as? SttSelection.Model)?.ref
            ?.takeIf { it != SttSelectionController.SYSTEM_STT_REF && !OnDeviceCatalog.isOnDevice(it) }
        return when (use) {
            CallUse.InApp -> shared
            CallUse.Phone -> when (val own = selections.callStt) {
                null -> shared
                // AI 电话自己选的是语音包:照实说没有可用的,不悄悄改用语音输入那一个
                else -> own.takeUnless(OnDeviceCatalog::isOnDevice)
            }
        }
    }

    fun speakRef(use: CallUse): VoiceModelRef? = when (use) {
        CallUse.InApp -> selections.tts
        CallUse.Phone -> selections.callTts ?: selections.tts
    }

    /** The phone's own voice when calls have their own speak model, else the voice chosen for reading aloud. */
    private fun voice(use: CallUse): String? =
        selections.callTtsVoice.takeIf { use == CallUse.Phone && selections.callTts != null && it.isNotBlank() }
            ?: VoiceSettings.get(context).state.value.voice.takeIf { it.isNotBlank() && !(use == CallUse.Phone && selections.callTts != null) }

    /** 和前台用同一个思考模型(见 [deskModel])。 */
    private fun thinkModel(): ChatModel? = deskModel(context)

    /** The first thing missing, or null when a standard call can start. Reads no secrets. */
    fun blocker(use: CallUse, customBrain: Boolean = false, customListener: Boolean = false, systemVoice: Boolean = false): StandardBlocker? {
        if (!customListener) {
            val listen = listenRef(use) ?: return StandardBlocker.NoListenModel
            if (!configured(listen)) return StandardBlocker.ListenNotConfigured
        }
        if (!systemVoice) {
            val speak = speakRef(use) ?: return StandardBlocker.NoSpeakModel
            if (!configured(speak)) return StandardBlocker.SpeakNotConfigured
        }
        if (!customBrain && thinkModel() == null) return StandardBlocker.NoThinkModel
        return null
    }

    private fun configured(ref: VoiceModelRef): Boolean = runCatching {
        val snapshot = environment.catalog.state.value
        val service = snapshot.services.firstOrNull { it.id == ref.serviceId } ?: return false
        snapshot.models.any { it.serviceId == ref.serviceId && it.id == ref.modelId } &&
            environment.accountResolver.credentialsConfigured(service)
    }.getOrDefault(false)

    /**
     * Opens a standard call. [instructions] are the call's own rules (phone policy, or the in-app voice rules);
     * [tools] are offered to the thinking model and surface as function calls. Throws [VoiceModelError] when
     * something is missing. [prior] seeds the thinking model's history with the conversation so far (only when the
     * brain has none yet); [background] is fetched before every model call (the front desk's task board and memory).
     */
    fun open(
        use: CallUse,
        instructions: String,
        tools: List<ToolSpec>,
        language: String?,
        prior: List<Turn> = emptyList(),
        background: DeskBackground? = null,
        customBrain: DeskBrain? = null,
        // superline: A provisioned company recognizer accepts the same call audio as catalog services.
        customListener: ((StreamingRecorder) -> SpeechSession)? = null,
        systemVoice: Boolean = false,
        // superline: A provisioned speaker (the server's voice) streams each piece itself and needs no catalog speak model.
        customSpeaker: ((String) -> kotlinx.coroutines.flow.Flow<CascadeVoiceSession.PcmAudioOut>)? = null,
        meter: ConversationMeter? = null,
    ): CascadeVoiceSession {
        blocker(use, customBrain != null, customListener != null, systemVoice || customSpeaker != null)?.let {
            throw VoiceModelError.IncompleteConfig("Standard call is not ready: $it")
        }
        val listen = customListener ?: listenRef(use)!!.let { ref ->
            // 备援链里的本机语音包通话也不用
            val backups = environment.stt.backupsFor(ref).filterNot(OnDeviceCatalog::isOnDevice)
            val start: (StreamingRecorder) -> SpeechSession = { feed ->
                environment.stt.start(context, ref, language, SttHooks(recorder = feed), backups)
            }
            start
        }
        // superline: with a custom speaker no catalog speaker is resolved (the unused system model holds no engine).
        val tts = if (systemVoice || customSpeaker != null) SystemTtsModel(
            context = context,
            engineFactory = { AndroidSystemTtsEngine(it) },
            resolvedLanguage = { AppLanguage.resolved(context) },
            outputDir = { File(context.cacheDir, "voice") },
        ) else environment.tts.createSpeaker(context, checkNotNull(speakRef(use)), TtsCapabilities())
        val voice = if (systemVoice) null else voice(use)
        val speed = VoiceSettings.get(context).state.value.speed.takeIf { it > 0f && it != 1f }
        // 口语说明只放一次:前台的口语提示词自己已经带着。
        val system = if (instructions.startsWith(LlmBrain.SPOKEN_STYLE)) instructions else LlmBrain.SPOKEN_STYLE + "\n\n" + instructions
        val brain = customBrain ?: LlmBrain(
            thinkModel() ?: throw VoiceModelError.IncompleteConfig("No chat model"),
            system, tools, background = background, log = { Log.w(TAG, it) }, recordRequest = use == CallUse.InApp,
        )
        brain.seed(prior)
        val s = selections
        return CascadeVoiceSession(
            brain = brain,
            listen = listen,
            speak = { text ->
                val response = tts.synthesize(TtsRequest(text, voice = voice, speed = speed, format = "wav"))
                val wav = Pcm16.parseWav(response.bytes)
                    ?: throw VoiceModelError.Protocol(VoiceErrorCategory.UNSUPPORTED, "Speech is not WAV audio")
                CascadeVoiceSession.PcmAudioOut(Pcm16.toBytes(wav.samples), wav.sampleRate)
            },
            silenceMs = s.silenceMs.coerceIn(VoiceSelections.MIN_SILENCE_MS, VoiceSelections.MAX_SILENCE_MS),
            bargeIn = s.bargeIn,
            speakStream = customSpeaker, // superline: see the parameter above
            meter = meter,
        )
    }

    private companion object {
        const val TAG = "MikaCascade"
    }
}
