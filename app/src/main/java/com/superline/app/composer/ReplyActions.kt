package com.superline.app.composer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.superline.app.bootstrap.ManagedInstallation
import com.superline.app.voice.ManagedCallSpeech
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.media.splitForSpeech
import com.wangzan101.mika.voice.VoicePlayback
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import androidx.lifecycle.compose.LifecycleStartEffect
import com.wangzan101.mika.chat.ui.copyMessage
import com.wangzan101.mika.ui.theme.MikaIcons
import java.util.Locale

internal class ReplyPlayback(
    private val play: (token: String, text: String) -> Unit,
    private val stopEngine: () -> Unit,
) {
    var activeId by mutableStateOf<String?>(null)
        private set
    private var generation = 0L
    private var activeToken: String? = null

    fun toggle(id: String, text: String) {
        if (activeId == id) {
            stop()
            return
        }
        if (text.isBlank()) return
        val token = (++generation).toString()
        activeId = id
        activeToken = token
        play(token, text)
    }

    fun complete(token: String): Boolean {
        if (token != activeToken) return false
        activeId = null
        activeToken = null
        return true
    }

    fun stop() {
        if (activeId == null) return
        activeId = null
        activeToken = null
        stopEngine()
    }
}

@Composable
internal fun rememberReplyPlayback(): ReplyPlayback {
    val context = LocalContext.current
    val app = context.applicationContext as? MikaApp
    val scope = rememberCoroutineScope()
    val state = remember(context, app, scope) {
        val system = SystemReplySpeech(context)
        var job: Job? = null
        lateinit var playback: ReplyPlayback
        playback = ReplyPlayback(play = play@{ token, text ->
            job?.cancel()
            // The managed app reads replies with the server's voice; the phone's engine says it when the server fails.
            val server = app?.takeIf { ManagedInstallation.enabled }?.managedInstallation?.speechModel()
            if (app != null && server != null) {
                system.stop()
                job = scope.launch {
                    var started = false
                    var handedOver = false
                    try {
                        val requests = splitForSpeech(text).map {
                            TtsRequest(it, voice = ManagedCallSpeech.DEFAULT_VOICE, format = "pcm")
                        }
                        app.voicePlayer.playRequests(server, requests, streaming = true, onStarted = { started = true })
                        app.voicePlayer.state.first { it !is VoicePlayback.Playing && it !is VoicePlayback.Loading }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        app.voicePlayer.stop()
                        if (started) {
                            Toast.makeText(context, "读不出来，过一会儿再试。", Toast.LENGTH_SHORT).show()
                        } else {
                            handedOver = true
                            system.play(token, text) { completed -> playback.complete(completed); Unit }
                        }
                    } finally {
                        if (!handedOver) playback.complete(token)
                    }
                }
                return@play
            }
            val tts = app?.let { VoiceModelEnvironment.get(it).tts }
            val configured = app != null && if (tts?.migrated == true) tts.current() != null
                else app.voiceSettings.state.value.choice != null
            if (app == null || !configured) {
                // superline: Keep the device engine available for installations without a selected model.
                system.play(token, text) { completed -> playback.complete(completed); Unit }
            } else {
                system.stop()
                job = scope.launch {
                    try {
                        app.speak(text)
                        app.voicePlayer.state.first { it !is VoicePlayback.Playing && it !is VoicePlayback.Loading }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        Toast.makeText(context, "读不出来，请查看语音设置。", Toast.LENGTH_SHORT).show()
                    } finally {
                        playback.complete(token)
                    }
                }
            }
        }, stopEngine = {
            if (job?.isActive == true) {
                job?.cancel()
                app?.voicePlayer?.stop()
            }
            system.stop()
        })
        playback to system
    }
    LifecycleStartEffect(state) { onStopOrDispose { state.first.stop() } }
    DisposableEffect(state) { onDispose { state.first.stop(); state.second.close() } }
    return state.first
}

internal fun redactReply(text: String, token: String): String =
    com.superline.core.mcp.safeConfirmationText(
        com.superline.core.mcp.visibleToolText(if (token.isBlank()) text else text.replace(token, "[已隐藏]")),
    )

@Composable
internal fun ReplyActions(id: String, text: String, playback: ReplyPlayback) {
    if (text.isBlank()) return
    val context = LocalContext.current
    val safeText = remember(text) { redactReply(text, com.superline.app.bootstrap.InstallationBearer.get(context)) }
    val speaking = playback.activeId == id
    Row {
        ComposerButton(if (speaking) MikaIcons.Stop else MikaIcons.Sound, if (speaking) "停止朗读" else "朗读",
            onClick = { playback.toggle(id, safeText) })
        ComposerButton(MikaIcons.Copy, stringResource(R.string.chat_copy), onClick = { copyMessage(context, safeText) })
        ComposerButton(MikaIcons.Share, "转发", onClick = {
            try {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, safeText)
                context.startActivity(Intent.createChooser(intent, "转发"))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "转发不了，再试一次。", Toast.LENGTH_SHORT).show()
            }
        })
    }
}

private class SystemReplySpeech(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var pending: Pair<String, String>? = null
    private var initialization = 0
    private var initTimeout: Runnable? = null
    private var ready = false
    private var closed = false
    private var completion: ((String) -> Unit)? = null
    private var activeToken: String? = null

    fun play(token: String, text: String, onComplete: (String) -> Unit) {
        completion = onComplete
        activeToken = token
        if (closed) return
        if (ready) {
            speak(token, text)
            return
        }
        pending = token to text
        if (engine != null) return
        val attempt = ++initialization
        initTimeout = Runnable { initialized(attempt, TextToSpeech.ERROR) }.also {
            main.postDelayed(it, 5_000L)
        }
        try {
            engine = TextToSpeech(context.applicationContext) { status ->
                main.post { initialized(attempt, status) }
            }
        } catch (_: RuntimeException) {
            initialized(attempt, TextToSpeech.ERROR)
        }
    }

    private fun initialized(attempt: Int, status: Int) {
        if (closed || attempt != initialization || initTimeout == null) return
        initTimeout?.let(main::removeCallbacks)
        initTimeout = null
        val tts = engine
        val request = pending
        pending = null
        val chineseReady = tts != null && status == TextToSpeech.SUCCESS && runCatching {
            tts.setLanguage(Locale.SIMPLIFIED_CHINESE) >= TextToSpeech.LANG_AVAILABLE ||
                tts.setLanguage(Locale.CHINESE) >= TextToSpeech.LANG_AVAILABLE
        }.getOrDefault(false)
        if (tts == null || !chineseReady) {
            engine = null
            tts?.shutdown()
            request?.let { failed(it.first, unavailable = true) }
            return
        }
        ready = true
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
            override fun onDone(utteranceId: String) {
                if (utteranceId.endsWith(":last")) main.post { complete(utteranceId.substringBefore(':')) }
            }
            @Deprecated("Called by older speech engines")
            override fun onError(utteranceId: String) {
                main.post { failed(utteranceId.substringBefore(':')) }
            }
            override fun onError(utteranceId: String, errorCode: Int) {
                main.post { failed(utteranceId.substringBefore(':'), unavailable = errorCode == TextToSpeech.ERROR_NOT_INSTALLED_YET) }
            }
        })
        request?.let { speak(it.first, it.second) }
    }

    private fun speak(token: String, text: String) {
        val tts = engine ?: return
        val chunks = speechChunks(text, TextToSpeech.getMaxSpeechInputLength())
        chunks.forEachIndexed { index, chunk ->
            val suffix = if (index == chunks.lastIndex) "last" else index.toString()
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (tts.speak(chunk, mode, null, "$token:$suffix") == TextToSpeech.ERROR) {
                failed(token)
                return
            }
        }
    }

    private fun failed(token: String, unavailable: Boolean = false) {
        if (complete(token)) {
            stop()
            val message = if (unavailable) "这台手机不能朗读" else "读不出来。请到手机设置的「文字转语音」里看看有没有中文。"
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun complete(token: String): Boolean {
        if (token != activeToken) return false
        activeToken = null
        completion?.invoke(token)
        completion = null
        return true
    }

    fun stop() {
        activeToken = null
        completion = null
        pending = null
        engine?.stop()
    }

    fun close() {
        closed = true
        initTimeout?.let(main::removeCallbacks)
        initTimeout = null
        stop()
        engine?.shutdown()
        engine = null
    }
}

internal fun speechChunks(text: String, limit: Int): List<String> = buildList {
    require(limit >= 2)
    var start = 0
    while (start < text.length) {
        var end = minOf(start + limit, text.length)
        if (end < text.length) {
            val sentence = text.lastIndexOfAny(charArrayOf('。', '！', '？', '\n', '!', '?'), end - 1)
            if (sentence >= start + limit / 2) end = sentence + 1
            if (text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) end--
        }
        add(text.substring(start, end))
        start = end
    }
}
