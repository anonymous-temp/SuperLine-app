package com.superline.core.cloud

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * What a cloud step hands to the person's own phone (docs/design/cloud-local-phones.md): what it found, and where to go
 * on (an app link, a web page, or a path to follow in the app). Code checks structure, types, lengths and link schemes;
 * the words are the executor model's own and are kept as written.
 */
data class CloudHandover(val summary: String, val found: List<Found>, val proceed: Continue) {
    data class Found(val title: String, val detail: String? = null, val link: String? = null)
    data class Continue(val app: String? = null, val link: String? = null, val path: String? = null)

    fun toJson(): JsonObject = buildJsonObject {
        put("summary", summary)
        putJsonArray("found") {
            for (item in found) addJsonObject {
                put("title", item.title)
                item.detail?.let { put("detail", it) }
                item.link?.let { put("link", it) }
            }
        }
        putJsonObject("continue") {
            proceed.app?.let { put("app", it) }
            proceed.link?.let { put("link", it) }
            proceed.path?.let { put("path", it) }
        }
    }

    /** As the person reads it in the chat: the conclusion and what was found, one line each, without links. */
    fun displayText(): String = buildString {
        append(summary)
        for (item in found) {
            if (isNotEmpty()) append('\n')
            append("· ").append(item.title)
            item.detail?.let { append("：").append(it) }
        }
    }.trim()

    companion object {
        private val LINK = Regex("""([a-zA-Z][a-zA-Z0-9+.-]{1,30})://\S+""")
        private val REFUSED = setOf("javascript", "file", "content", "data", "intent", "about", "blob", "chrome", "android-app")
        private const val FOUND_MAX = 10
        /** The trailing object is looked for in this many last characters of a reply. */
        private const val TAIL = 6000

        /** A handover in the wire shape, cleaned; null when it holds nothing. */
        fun parse(value: JsonElement?): CloudHandover? {
            val raw = value as? JsonObject ?: return null
            val found = (raw["found"] as? JsonArray).orEmpty().mapNotNull { item ->
                val entry = when (item) {
                    is JsonPrimitive -> if (item.isString) JsonObject(mapOf("title" to item)) else return@mapNotNull null
                    is JsonObject -> item
                    else -> return@mapNotNull null
                }
                val title = text(entry["title"], 120) ?: return@mapNotNull null
                Found(title, text(entry["detail"], 300), link(entry["link"]))
            }.take(FOUND_MAX)
            val proceed = (raw["continue"] as? JsonObject)?.let {
                Continue(text(it["app"], 60), link(it["link"]), text(it["path"], 400))
            } ?: Continue()
            val summary = text(raw["summary"], 600).orEmpty()
            if (summary.isEmpty() && found.isEmpty() && proceed == Continue()) return null
            return CloudHandover(summary, found, proceed)
        }

        /**
         * The executor's final reply split into its words and the handover object it ends with (the brief asks for one on
         * the last line). A format read, not a language one: the last JSON object that runs to the end of the reply.
         */
        fun split(reply: String): Pair<String, CloudHandover?> {
            val lines = reply.lines().filterNot { it.trim().startsWith("```") }.joinToString("\n").trim()
            val end = lines.lastIndexOf('}')
            if (end < 0 || lines.substring(end + 1).isNotBlank()) return lines to null
            val from = maxOf(0, lines.length - TAIL)
            var start = lines.indexOf('{', from)
            while (start in 0 until end) {
                val parsed = runCatching { Json.parseToJsonElement(lines.substring(start, end + 1)) as? JsonObject }.getOrNull()
                if (parsed != null) return lines.substring(0, start).trim() to parse(parsed)
                start = lines.indexOf('{', start + 1)
            }
            return lines to null
        }

        private fun text(value: JsonElement?, limit: Int): String? {
            val raw = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val words = buildString {
                var space = false
                for (ch in raw) {
                    if (ch.isWhitespace() || ch.isISOControl()) space = isNotEmpty()
                    else {
                        if (space) append(' ')
                        space = false
                        append(ch)
                    }
                }
            }
            return words.take(limit).takeIf { it.isNotEmpty() }
        }

        private fun link(value: JsonElement?): String? {
            val raw = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
            if (raw.length > 1000) return null
            val match = LINK.matchEntire(raw) ?: return null
            return raw.takeUnless { match.groupValues[1].lowercase() in REFUSED }
        }
    }
}
