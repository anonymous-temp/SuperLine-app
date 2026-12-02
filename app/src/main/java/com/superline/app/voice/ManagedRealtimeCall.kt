package com.superline.app.voice

import android.content.Context
import com.superline.core.personal.RealtimeCallRecord
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.calls.CallVoiceProtocol
import com.wangzan101.mika.calls.OpenAiCallProtocol
import com.wangzan101.mika.calls.VolcRealtimeClient
import com.wangzan101.mika.calls.VolcRealtimeConfig
import com.wangzan101.mika.calls.VolcRealtimeCredentials
import com.wangzan101.mika.calls.VolcRealtimeSession
import com.wangzan101.mika.personal.PersonalRuntime
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

/**
 * The managed personal call as a realtime call through our server (round 25): the person can cut in at any time. The
 * server owns the session (persona, date, snapshot, its own tools); the phone brings its audio, the conversation's task
 * board and the tools only the phone can do, which the personal agent runs ([runTool]).
 *
 * [open] returns once the server's session is ready (`session.updated`). Anything that fails before that throws, and
 * the caller opens the ordinary (cascade) call instead, silently. After a call whose session was ready, its turns are
 * written into the conversation from the server's transcript ([RealtimeCallSync]).
 */
class ManagedRealtimeCall internal constructor(
    private val endpoint: RealtimeCallEndpoint,
    private val bearer: String,
    private val runtime: PersonalRuntime,
    private val sync: RealtimeCallSync?,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun open(conversationId: String, listener: ManagedRealtimeListener): VolcRealtimeSession {
        val serverCallId = AtomicReference<String?>(null)
        val wire = ManagedRealtimeEndpoint(endpoint.url, bearer, RealtimeCallTools.specs(), object : ManagedRealtimeListener {
            override fun started(callId: String) {
                serverCallId.set(callId)
                listener.started(callId)
            }
            override fun tool(callId: String, running: Boolean) = listener.tool(callId, running)
            override fun ended(message: String) = listener.ended(message)
        })
        val startedAt = now()
        // The server adds the persona; the phone's instructions are only what it knows: this conversation's tasks.
        val board = withContext(Dispatchers.IO) { runtime.callBoard(conversationId) }.take(MAX_BOARD_CHARS)
        val session = VolcRealtimeClient(http, endpoint.url.toString()).connect(
            VolcRealtimeCredentials(),
            VolcRealtimeConfig(
                systemPrompt = board,
                speaker = OpenAiCallProtocol.VOICE,
                model = endpoint.model ?: OpenAiCallProtocol.MODEL,
                protocol = CallVoiceProtocol.OPENAI_REALTIME,
                managed = wire,
            ),
        )
        serverCallId.get()?.let { id ->
            sync?.add(PendingRealtimeCall(id, conversationId, startedAt))
            scope.launch {
                session.awaitClosed()
                // A failed write stays in the pending list for the next launch; it never reaches the app's scope.
                runCatching { sync?.afterCall(id, recorder) }
            }
        }
        return session
    }

    /** A phone tool the call's model called, run by the personal agent with the person's words of that turn. */
    suspend fun runTool(conversationId: String, callId: String?, name: String, args: JsonObject, words: String?, turn: Int): JsonObject =
        RealtimeCallTools.result(runtime.callTool(conversationId, name, args.toString(), words.orEmpty(), RealtimeCallTools.sourceId(callId, turn)))

    /** Notes for the call's model when this conversation's tasks come back while the call is on. */
    fun taskNotes(conversationId: String): Flow<String> = RealtimeCallTools.taskNotes(runtime.callTasks(conversationId))

    private val recorder = RealtimeCallRecorder { conversationId: String, record: RealtimeCallRecord, phoneStartedAt: Long ->
        runtime.recordCallTurns(conversationId, record, phoneStartedAt)
    }

    companion object {
        private const val MAX_BOARD_CHARS = 4_000
        // Our server is reached directly, as every other managed request (SuperlineClient.managedHttp); OkHttp pings the
        // socket every 15 s, well inside the entry's 120 s read timeout.
        private val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS).build()

        /**
         * The realtime call for this installation, or null for the ordinary call: not the managed build, no valid
         * `voice.realtime_call` in the bootstrap (the server sends it only to builds 107 on), or no device token.
         */
        fun forCall(context: Context, managed: Boolean): ManagedRealtimeCall? {
            if (!managed) return null
            val app = context.applicationContext as MikaApp
            val installation = app.managedInstallation
            val endpoint = RealtimeCallEndpoint.from(installation.config?.voice?.realtimeCall, installation.apiBase) ?: return null
            val bearer = installation.token.takeIf { it.isNotBlank() } ?: return null
            return ManagedRealtimeCall(endpoint, bearer, app.personal, installation.realtimeCalls, app.appScope)
        }
    }
}
