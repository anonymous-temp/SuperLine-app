package com.superline.core.personal

import com.superline.core.mcp.safeConfirmationText
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.core.personal.PersonalStore
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

private const val MAX_PART_CHARS = 12_000
private const val MAX_PARTS = 40
private val patientOffset = ZoneOffset.ofHours(8)

enum class MemoryStage { Saving, Accepted, PendingSync, Readable, NotRemembered, Clarify, Disabled, Unavailable, Unknown }
data class MemoryWrite(val stage: MemoryStage, val message: String, val ref: String? = null)

/**
 * The outcome of forgetting or changing one remembered line. [stage] is one of forgotten, updated, unchanged,
 * ambiguous, not_found, disabled, unavailable or unknown. [text] and [original] are what the line said, so the
 * conversation can stop repeating it; [candidates] are the close matches when the patient must choose.
 */
data class MemoryChange(
    val stage: String, val text: String? = null, val original: String? = null, val candidates: List<String> = emptyList(),
    /** For an update: what the line said before. [text] is then the new wording. */
    val previous: String? = null,
)

interface PersonalMemory {
    /** Whether memory is switched on. The tools that forget or change a line are offered only then. */
    val available: Boolean get() = true
    suspend fun open(): String
    suspend fun remember(text: String, users: List<PersonalMessage>): String
    suspend fun write(
        text: String, users: List<PersonalMessage>, requestId: String? = null,
        addressAs: String? = null, category: String? = null,
    ): MemoryWrite =
        MemoryWrite(MemoryStage.Unknown, remember(text, users))
    suspend fun recall(query: String): String
    /** Forget the line the patient described. Stock memory has no such operation. */
    suspend fun forget(text: String, requestId: String? = null): MemoryChange = MemoryChange("unavailable")
    /** Change one line to a new value in one step. */
    suspend fun update(
        text: String, oldValue: String?, newValue: String, newText: String, source: String, requestId: String? = null,
    ): MemoryChange = MemoryChange("unavailable")
}

@Serializable
data class PersonalTurnPart(val role: String, val text: String, val ts: String, val action: String? = null)

@Serializable
data class PersonalOutboxTurn(val owner: String, val requestId: String, val parts: List<PersonalTurnPart>)

/** Limit a batch to one server request while leaving later pending messages for the next turn. */
fun managedTurnBatch(messages: List<PersonalMessage>): List<PersonalMessage> {
    var available = MAX_PARTS - 3 // Reserve room for a long reply.
    return messages.takeWhile {
        available -= splitText(it.text).size
        available >= 0
    }
}

fun completePersonalTurn(
    state: PersonalState, users: List<PersonalMessage>, answer: PersonalMessage?, owner: String?,
    requireServerTime: Boolean = false,
    // superline: A turn that forgot or changed a memory is not material for automatic learning.
    memoryEdit: Boolean = false,
): PersonalState {
    val ids = users.mapTo(mutableSetOf()) { it.id }
    val next = state.copy(messages = state.messages.map { if (it.id in ids) it.copy(handled = true) else it } + listOfNotNull(answer))
    if (owner == null || answer == null || answer.error || answer.text.isBlank()) return next
    val patientMessages = users.filter { it.role == "user" && it.taskId == null && !it.error }
    if (requireServerTime && (answer.serverTime == null || patientMessages.any { it.serverTime == null })) return next
    fun partsOf(message: PersonalMessage) =
        splitText(safeConfirmationText(message.text)).map { part ->
            val timestamp = message.serverTime ?: Instant.ofEpochMilli(message.at).atOffset(patientOffset).toString()
            PersonalTurnPart(message.role, part, timestamp, if (message.role == "user" && memoryEdit) "memory" else null)
        }
    val userParts = patientMessages.flatMap(::partsOf)
    if (userParts.none { it.text.isNotBlank() }) return next
    val parts = userParts + partsOf(answer).take(MAX_PARTS - userParts.size)
    return next.copy(turnOutbox = state.turnOutbox + PersonalOutboxTurn(owner, "turn-${answer.id}-${answer.at}", parts))
}

private fun splitText(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = (start + MAX_PART_CHARS).coerceAtMost(text.length)
        if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        add(text.substring(start, end))
        start = end
    }
}

/** One delivery loop per store. Removal happens only after the receiver acknowledges processing. */
suspend fun drainPersonalTurns(
    store: PersonalStore, activeOwner: Flow<String?>, send: suspend (PersonalOutboxTurn) -> Boolean,
) {
    activeOwner.distinctUntilChanged().collectLatest { owner ->
        if (owner == null) return@collectLatest
        var backoff = 2_000L
        while (true) {
            val turn = store.state.map { s -> s.turnOutbox.firstOrNull { it.owner == owner } }.first { it != null }
                ?: continue
            val accepted = try {
                // Pre-upgrade queues can contain assistant-only replies. Drop them before sending.
                val hasPatientSpeech = turn.parts.any { it.role == "user" && it.text.isNotBlank() }
                (!hasPatientSpeech || send(turn)).also { acknowledged ->
                    if (acknowledged) store.update { state ->
                        state.copy(turnOutbox = state.turnOutbox.filterNot { it.owner == owner && it.requestId == turn.requestId })
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { false }
            if (accepted) backoff = 2_000L
            else {
                delay(backoff)
                backoff = (2 * backoff).coerceAtMost(300_000)
            }
        }
    }
}
