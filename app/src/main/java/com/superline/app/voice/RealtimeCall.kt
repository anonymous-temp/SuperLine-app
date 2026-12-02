package com.superline.app.voice

import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.core.personal.PersonalTask
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The realtime call the bootstrap offers (`voice.realtime_call`, builds 107 on): our server's relay at `/v1/realtime`
 * on the API's own host and port. [url] is the HTTP form OkHttp opens as a WebSocket (`wss://` on the wire).
 */
internal class RealtimeCallEndpoint(val url: HttpUrl, val model: String?) {
    companion object {
        const val PATH = "/v1/realtime"
        const val PROTOCOL = "openai-realtime"
        /** The phone plays 24 kHz; a server that would send another rate is not used. */
        const val OUTPUT_RATE = 24_000
        private val modelName = Regex("[A-Za-z0-9._:/-]{1,128}")

        /**
         * The endpoint of the bootstrap block [raw], or null for the ordinary call only: the block is absent or not an
         * object, names another protocol or output rate, or its URL is not `wss://` (`ws://` only beside a plain-HTTP
         * lab API) on the same host and port as [apiBase] with the path `/v1/realtime`, no query, user or fragment.
         * Other fields and unknown ones are not checked: the server owns them.
         */
        fun from(raw: JsonElement?, apiBase: String): RealtimeCallEndpoint? {
            val block = raw as? JsonObject ?: return null
            val address = block.text("url") ?: return null
            if (address != address.trim()) return null
            block["protocol"]?.let { if ((it as? JsonPrimitive)?.contentOrNull != PROTOCOL) return null }
            block["output_sample_rate"]?.let { if ((it as? JsonPrimitive)?.intOrNull != OUTPUT_RATE) return null }
            val api = apiBase.toHttpUrlOrNull() ?: return null
            val url = when {
                address.startsWith("wss://") -> ("https://" + address.removePrefix("wss://")).toHttpUrlOrNull()
                address.startsWith("ws://") -> ("http://" + address.removePrefix("ws://")).toHttpUrlOrNull()
                else -> null
            } ?: return null
            if (url.scheme != api.scheme || url.host != api.host || url.port != api.port || url.encodedPath != PATH ||
                url.encodedQuery != null || url.encodedFragment != null || url.encodedUsername.isNotEmpty() ||
                url.encodedPassword.isNotEmpty()) return null
            return RealtimeCallEndpoint(url, block.text("model")?.takeIf(modelName::matches))
        }

        private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}

/**
 * What the realtime client needs to open our server's relay instead of a provider: the URL, the device token (sent as
 * `Authorization: Bearer`), the phone's own tools for the session and who hears the server's own events.
 */
class ManagedRealtimeEndpoint(
    val url: HttpUrl,
    internal val bearer: String,
    val tools: List<JsonObject>,
    val listener: ManagedRealtimeListener = object : ManagedRealtimeListener {},
) {
    val toolNames: Set<String> = tools.mapNotNull { (it["name"] as? JsonPrimitive)?.contentOrNull }.toSet()

    override fun toString(): String = "ManagedRealtimeEndpoint(redacted)"
}

/**
 * Our server's own events in a realtime call. Called on the socket's thread while the session holds its lock: an
 * implementation hands work off and never blocks.
 */
interface ManagedRealtimeListener {
    /** `superline.call.started`: the id the call's transcript is fetched by afterwards. */
    fun started(callId: String) {}
    /** `superline.tool`: a server tool of the call is [running] or done. */
    fun tool(callId: String, running: Boolean) {}
    /** `superline.call.ended`: the server is ending the call; [message] is its plain line for the person. */
    fun ended(message: String) {}
}

/**
 * The managed call's connection rule: the realtime call's session from [open], or null when anything failed before the
 * session was ready (the server refused or closed it, the handshake or the network failed, it timed out). The caller then
 * opens the ordinary call instead, silently. Cancellation (the person hung up) is not a failure and is passed on.
 */
internal suspend fun <S : Any> realtimeOrNull(open: suspend () -> S): S? = try {
    open()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** The server's call id (`rtc_…`) as the app accepts it: it becomes a path segment and a message id. */
internal object RealtimeCallIds {
    private val shape = Regex("[A-Za-z0-9_-]{1,40}")
    fun valid(id: String) = shape.matches(id)
}

/**
 * The person's words of the current turn of a call, for a phone tool's "原话". A turn starts when the person starts
 * speaking; its words are the final transcript. A tool call can arrive before that transcript: [await] then waits a
 * little for it.
 */
internal class CallTurnWords {
    private data class Turn(val number: Int, val words: String?)
    private val state = MutableStateFlow(Turn(0, null))

    val turn: Int get() = state.value.number

    fun started() = state.update { Turn(it.number + 1, null) }

    /** A final transcript (or typed words): the words of the current turn. */
    fun heard(text: String) = state.update { it.copy(words = text) }

    /** The words of [turn], waiting up to [timeoutMs]; null when not heard in time or a newer turn has begun. */
    suspend fun await(turn: Int, timeoutMs: Long): String? {
        if (turn == 0 && state.value.let { it.number == 0 && it.words == null }) return null
        return withTimeoutOrNull(timeoutMs) { state.first { it.number != turn || it.words != null } }
            ?.takeIf { it.number == turn }?.words
    }
}

/** Whether a server tool of the call is running (the call page then shows that it is busy). */
internal class RealtimeToolActivity {
    private val running = HashSet<String>()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    @Synchronized fun update(callId: String, running: Boolean) {
        if (running) this.running += callId else this.running -= callId
        _busy.value = this.running.isNotEmpty()
    }

    @Synchronized fun clear() {
        running.clear()
        _busy.value = false
    }
}

/** The phone's own tools in a realtime call and their answers. */
internal object RealtimeCallTools {
    /** The realtime client refuses a tool result longer than this (`VolcRealtimeProtocol.MAX_TOOL_RESULT_CHARS`). */
    const val MAX_RESULT_CHARS = 2_048

    /** The personal agent's own specs of the call's phone tools, in the OpenAI Realtime function shape. */
    fun specs(): List<JsonObject> = PersonalAgent.CALL_TOOLS.map { spec ->
        buildJsonObject {
            put("type", "function")
            put("name", spec.name)
            put("description", spec.description)
            put("parameters", Json.parseToJsonElement(spec.parametersJsonSchema))
        }
    }

    /** The id the person's turn stands under for a phone tool: one task per request per turn of a call. */
    fun sourceId(callId: String?, turn: Int) = "call:${callId ?: "local"}:turn$turn"

    /** The agent's JSON result as the tool's answer; words that are not a JSON object are wrapped, too long is refused. */
    fun result(text: String): JsonObject {
        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: buildJsonObject { put("result", text) }
        return if (parsed.toString().length <= MAX_RESULT_CHARS) parsed
        else buildJsonObject { put("ok", false); put("error", "result_too_long") }
    }

    val unavailable: JsonObject get() = buildJsonObject { put("ok", false); put("error", "现在办不了。") }

    /**
     * A note for the call's model when one of this conversation's tasks comes back while the call is on: finished
     * (and delivered to the chat), or asking the person something. Code composes it from the task's fields; it never
     * reads what the task says. Null for any other change.
     */
    fun taskNote(before: PersonalTask?, after: PersonalTask): String? {
        val done = after.terminal && after.delivered
        if (done && (before == null || !(before.terminal && before.delivered))) {
            val outcome = when (after.status) {
                "completed" -> "办好了"
                "partial" -> "办了一部分"
                "cancelled" -> "停下了"
                else -> "没办成"
            }
            val result = after.result?.trim()?.take(600)?.takeIf { it.isNotEmpty() }?.let { "\n结果：$it" }.orEmpty()
            return "我在手机上办的「${after.title}」$outcome。$result\n用一两句话告诉对方。"
        }
        val request = after.inputRequestId
        if (after.status == "needs_you" && request != null && request != before?.inputRequestId) {
            return "我在手机上办的「${after.title}」需要对方回答：${after.detail.take(300)}。问对方；对方回答后，" +
                "用 answer_task 交过去（任务编号 ${after.id}，提问编号 $request）。"
        }
        return null
    }

    /** [taskNote]s for the changes of [tasks] after the first list (which is what the call already knew). */
    fun taskNotes(tasks: Flow<List<PersonalTask>>): Flow<String> = flow {
        var seen: Map<String, PersonalTask>? = null
        tasks.collect { list ->
            val before = seen
            seen = list.associateBy { it.id }
            if (before != null) for (task in list) taskNote(before[task.id], task)?.let { emit(it) }
        }
    }
}
