package com.superline.core.personal

import com.superline.core.mcp.safeConfirmationText
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * One turn of a realtime call as the server kept it (`GET /app/v1/realtime/calls/{id}`): what the person said, what the
 * assistant said, or a tool the call ran ([text] is then the tool's summary line). [index] is the turn's place in the
 * server's list; it numbers the message written for it, so a list written again writes nothing twice.
 */
data class RealtimeCallTurn(
    val index: Int,
    val role: String,
    val text: String,
    val at: String? = null,
    val tool: String? = null,
    val ok: Boolean = true,
    /** For a tool: `server` (the server ran it) or `phone` (the phone's own tool). */
    val side: String? = null,
)

/** A fetched call: whether the server has closed it, when it started (server time) and its turns in order. */
data class RealtimeCallRecord(val id: String, val ended: Boolean, val startedAt: String?, val turns: List<RealtimeCallTurn>)

/**
 * The realtime call's transcript in the personal conversation. Code reads only the structure (roles, times, lengths),
 * never what anybody said.
 */
object RealtimeCallTurns {
    const val MAX_TURNS = 400
    const val MAX_TEXT = 8_000
    /** The system entry a server tool's summary line is written as (shown as a plain notice in the chat). */
    const val TOOL_ENTRY = "call_tool"
    private val roles = setOf("user", "assistant", "tool")

    fun messageId(callId: String, index: Int) = "call:$callId:$index"

    /** The server's reply as a record; null when it is not the call asked for. Turns of an unknown shape keep their place. */
    fun parse(reply: JsonObject, callId: String): RealtimeCallRecord? {
        val call = reply["call"] as? JsonObject ?: return null
        if (call.text("id") != callId) return null
        val raw = call["turns"] as? JsonArray ?: JsonArray(emptyList())
        val turns = raw.take(MAX_TURNS).mapIndexedNotNull { index, element ->
            val turn = element as? JsonObject ?: return@mapIndexedNotNull null
            val role = turn.text("role")?.takeIf { it in roles } ?: return@mapIndexedNotNull null
            val text = (if (role == "tool") turn.text("summary") else turn.text("text")).orEmpty().trim().take(MAX_TEXT)
            RealtimeCallTurn(index, role, text, turn.text("at"), turn.text("name"),
                ok = (turn["ok"] as? JsonPrimitive)?.booleanOrNull != false, side = turn.text("side"))
        }
        return RealtimeCallRecord(callId, call.text("status") == "ended", call.text("started_at"), turns)
    }

    /**
     * The messages for [record]'s turns: the person's and the assistant's words as handled turns (no reply is owed, and
     * they never enter the turn outbox: the server already has them), a server tool's summary as a notice. A phone
     * tool's turn writes nothing (its task card is already in the chat); a turn with no words writes nothing.
     * Times are the phone's: [phoneStartedAt] plus each turn's offset from the call's start on the server, so a clock
     * difference between phone and server cannot reorder the chat.
     */
    fun messages(callId: String, record: RealtimeCallRecord, phoneStartedAt: Long, maskSecrets: Boolean): List<PersonalMessage> {
        val start = record.startedAt?.let(::instant)
        var last = phoneStartedAt
        return record.turns.mapNotNull { turn ->
            val offset = start?.let { s -> turn.at?.let(::instant)?.let { it - s } }?.coerceAtLeast(0) ?: 0
            val at = maxOf(last, phoneStartedAt + offset).also { last = it }
            val text = if (maskSecrets) safeConfirmationText(turn.text) else turn.text
            if (text.isBlank()) return@mapNotNull null
            val id = messageId(callId, turn.index)
            when (turn.role) {
                "user" -> PersonalMessage(id, "user", text, at, serverTime = turn.at)
                "assistant" -> PersonalMessage(id, "assistant", text, at, serverTime = turn.at)
                "tool" -> if (turn.ok && turn.side == "server") {
                    PersonalMessage(id, "system", text, at, systemType = TOOL_ENTRY, serverTime = turn.at)
                } else null
                else -> null
            }
        }
    }

    /**
     * [state] with the messages of [fresh] that are not there yet, placed where the call happened: before the first
     * message (after the summarised part) that is later than the call's first turn, such as a task card the call
     * started. Already written ids are skipped.
     */
    fun insert(state: PersonalState, fresh: List<PersonalMessage>): PersonalState {
        val known = state.messages.mapTo(HashSet()) { it.id }
        val added = fresh.filter { it.id !in known }
        if (added.isEmpty()) return state
        val first = added.first().at
        val from = state.covered.coerceIn(0, state.messages.size)
        val at = (from until state.messages.size).firstOrNull { state.messages[it].at > first } ?: state.messages.size
        return state.copy(messages = state.messages.subList(0, at) + added + state.messages.subList(at, state.messages.size))
    }

    private fun instant(text: String): Long? = runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
