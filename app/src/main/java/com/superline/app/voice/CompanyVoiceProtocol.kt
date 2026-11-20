package com.superline.app.voice

import com.wangzan101.mika.voice.LiveAsrError
import com.wangzan101.mika.voice.LiveAsrProtocol
import com.wangzan101.mika.voice.LiveAsrUpdate
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class CompanyVoiceProtocol(
    override val finalTimeoutMs: Long = 30_000,
    private val debug: ((String) -> Unit)? = null,
) : LiveAsrProtocol {
    override val finishAfterStop = true
    private var sessionId: String? = null

    override fun opening() = listOf("""{"type":"start","language":"zh-CN","mode":"chat_input","insert_mode":"stream"}""")
    override fun closing() = listOf("""{"type":"stop"}""")
    override fun cancelling() = listOf("""{"type":"cancel"}""")

    override fun read(message: String): LiveAsrUpdate {
        val event = Json.parseToJsonElement(message) as? JsonObject ?: return LiveAsrUpdate.None
        val type = event.string("type") ?: return LiveAsrUpdate.None
        val id = event.string("session_id")?.takeIf { it.isNotBlank() }
        val status = event.string("status")
        debug?.invoke("event=$type status=$status session_id=$id")
        if (sessionId != null && id != null && id != sessionId) return LiveAsrUpdate.None

        // Bind only from a lifecycle event on this socket. A late text event cannot claim it.
        if (type == "session.created" || type == "status" && status == "recording") {
            if (sessionId == null) sessionId = id
        }
        if (type == "error") throw LiveAsrError("company_voice")
        if (type == "status" && status == "recording") return LiveAsrUpdate.Started
        // Once bound, text must be attributable to this session.
        if (id != sessionId) return LiveAsrUpdate.None

        return when (type) {
            "insert.delta", "insert.replace", "transcript.partial", "transcript.final" ->
                event.string("text")?.let {
                    debug?.invoke("preview_chars=${it.length} session_id=$id")
                    LiveAsrUpdate.Text("", it)
                } ?: LiveAsrUpdate.None
            "insert.done" -> {
                val text = event.string("text") ?: throw IOException("Missing final ASR text")
                debug?.invoke("final_chars=${text.length} session_id=$id")
                LiveAsrUpdate.Ended(text)
            }
            else -> LiveAsrUpdate.None
        }
    }

    private fun JsonObject.string(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
