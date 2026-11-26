package com.superline.core.personal

import com.superline.core.mcp.safeConfirmationText
import kotlinx.serialization.json.*

/** The patient message that opened the turn: its id keys the write's request ID, its words travel as the source. */
data class PatientWriteTurn(val messageId: String, val words: String)

internal val patientRecordTools = setOf("checkin", "ledger_add")

/**
 * A record write carries the patient's own words of this turn as `source_text`, so the server keeps where the value
 * came from. Which value, date and field to write is the model's call; the server validates its own arguments.
 * No code here reads the words to decide whether the write may happen.
 */
internal fun withPatientSource(args: JsonObject, turn: PatientWriteTurn, maxLength: Int?): JsonObject {
    val words = safeConfirmationText(turn.words).trim()
    // The tool's own schema bounds the field (maxLength, in code points): the words are cut there, never refused.
    val quote = if (maxLength == null || words.codePointCount(0, words.length) <= maxLength) words
        else words.substring(0, words.offsetByCodePoints(0, maxLength))
    return if (quote.isEmpty()) JsonObject(args - "source_text") else JsonObject(args + ("source_text" to JsonPrimitive(quote)))
}
