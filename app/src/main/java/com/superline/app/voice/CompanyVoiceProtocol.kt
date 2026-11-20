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
        if (debug != null && type in events) {
            val label = status?.takeIf { it in states }
            val session = id?.takeIf { sessionNumber.matches(it) && !it.startsWith("cfm_") }
            debug.invoke("event=$type status=$label session_id=$session")
        }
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
                event.string("text")?.let { LiveAsrUpdate.Text("", it) } ?: LiveAsrUpdate.None
            "insert.done" -> {
                val text = event.string("text") ?: throw IOException("Missing final ASR text")
                LiveAsrUpdate.Ended(text)
            }
            else -> LiveAsrUpdate.None
        }
    }

    private companion object {
        val events = setOf("session.created", "status", "error", "insert.delta", "insert.replace",
            "transcript.partial", "transcript.final", "insert.done")
        val states = setOf("connecting", "recording", "processing", "stopped", "finished", "completed", "cancelled")
        val sessionNumber = Regex("(?:[a-z]{1,12}_)?[0-9a-fA-F]{8}(?:-?[0-9a-fA-F]{4}){3}-?[0-9a-fA-F]{12}|[0-9]{1,20}")
    }

    private fun JsonObject.string(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
