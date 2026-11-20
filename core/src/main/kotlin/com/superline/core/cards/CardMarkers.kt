package com.superline.core.cards

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Only the tool envelope can attach a card. Treat model-written references as display noise. */
object CardMarkers {
    private val fencedStart = """`+[ \t]*(?:\r?\n[ \t]*)?superline-[\w-]+"""
    private val fenced = Regex("""$fencedStart[^`]*`+""", RegexOption.IGNORE_CASE)
    private val unfinishedFence = Regex("""$fencedStart[^`]*$""", RegexOption.IGNORE_CASE)
    private val marker = Regex(
        """(?:`+[ \t]*(?:\r?\n[ \t]*)?)?superline-[\w-]+(?:[ \t]+|[ \t]*\r?\n[ \t]*(?=[\w-]+))?[\w:/.-]*(?:[ \t]*(?:\r?\n[ \t]*)?`+)?""",
        RegexOption.IGNORE_CASE,
    )
    private val bareId = Regex("""(?<![A-Za-z0-9_])card_[A-Za-z0-9_-]*""", RegexOption.IGNORE_CASE)
    private val possibleStart = listOf("superline-", "card_")
    private val prefixes = possibleStart.flatMap { word -> (1..word.length).map(word::take) }.sortedByDescending { it.length }
    private val openFence = Regex("""`+[ \t]*(?:\r?\n[ \t]*)?$""")

    fun strip(text: String, streaming: Boolean = false): String {
        val closed = fenced.replace(text, "")
        val body = if (streaming) unfinishedFence.replace(closed, "") else closed
        var safe = bareId.replace(marker.replace(body, ""), "")
        if (streaming) {
            val suffix = prefixes.firstOrNull { safe.endsWith(it, ignoreCase = true) }
            if (suffix != null) safe = safe.dropLast(suffix.length)
        }
        return if (streaming) openFence.replace(safe, "") else safe
    }

    fun fromTool(envelope: JsonObject?): List<String> {
        val ids = (envelope?.get("cards") as? JsonArray).orEmpty() + listOfNotNull(envelope?.get("card"))
        return ids.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
            .filter(CardReference::valid).distinct()
    }
}
