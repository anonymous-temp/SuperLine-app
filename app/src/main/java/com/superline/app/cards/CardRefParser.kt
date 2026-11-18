package com.superline.app.cards

import com.superline.core.cards.CardReference
import org.commonmark.node.Code
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

internal sealed interface ReplyPart
internal data class CardRef(val id: String) : ReplyPart
internal data class CardMarkdown(val text: String) : ReplyPart

/** Inspect the actual Markdown nesting before accepting standalone references. */
internal object CardRefParser {
    private val parser = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES).build()
    private val inline = Regex(""" {0,3}```superline-card[ \t]+(card_[0-9a-f]{12})```[ \t]*""")
    private val opening = Regex(""" {0,3}(`{3,})superline-card(?:[ \t]+(card_[0-9a-f]{12}))?[ \t]*""")
    private val closing = Regex(""" {0,3}(`{3,})[ \t]*""")
    // Models also put the whole marker inside a bare fence: ``` / superline-card card_x / ```.
    private val bareBody = Regex("""superline-card[ \t]+(card_[0-9a-f]{12})""")
    private val lineBreak = Regex("\r\n|\r|\n")

    fun parse(text: String): List<ReplyPart> {
        if ("superline-card" !in text) return listOf(CardMarkdown(text))
        val lineStarts = listOf(0) + lineBreak.findAll(text).map { it.range.last + 1 }.toList()
        val lines = lineBreak.split(text)
        val root = parser.parse(text)
        val references = mutableListOf<Triple<Int, Int, String>>()
        for (block in children(root)) {
            if (block is Paragraph) {
                for (code in children(block).filterIsInstance<Code>()) {
                    val span = code.sourceSpans.singleOrNull() ?: continue
                    val matched = inline.matchEntire(lines[span.lineIndex]) ?: continue
                    if (code.literal != "superline-card ${matched.groupValues[1]}" &&
                        !code.literal.matches(Regex("""superline-card[ \t]+card_[0-9a-f]{12}"""))) continue
                    references += Triple(span.lineIndex, span.lineIndex, matched.groupValues[1])
                }
            } else if (block is FencedCodeBlock) {
                val first = block.sourceSpans.firstOrNull()?.lineIndex ?: continue
                val body = block.literal.removeSuffix("\n")
                val labelled = opening.matchEntire(lines[first])
                val bare = if (labelled == null) bareBody.matchEntire(body)?.takeIf { closing.matches(lines[first]) } else null
                val fence = (labelled ?: bare?.let { closing.matchEntire(lines[first]) })?.groupValues?.get(1) ?: continue
                val idOnOpening = labelled?.groupValues?.get(2).orEmpty()
                val id = bare?.groupValues?.get(1) ?: idOnOpening.ifEmpty { body.trim() }
                if (!CardReference.valid(id) || idOnOpening.isNotEmpty() && body.isNotBlank()) continue
                val last = first + 1 + if (block.literal.isEmpty()) 0 else block.literal.count { it == '\n' }
                val end = lines.getOrNull(last)?.let(closing::matchEntire) ?: continue
                if (end.groupValues[1].length < fence.length) continue
                references += Triple(first, last, id)
            }
        }
        return buildList {
            var offset = 0
            for ((first, last, id) in references.sortedBy { it.first }) {
                val from = lineStarts[first]
                if (from < offset) continue
                if (offset < from) add(CardMarkdown(text.substring(offset, from)))
                add(CardRef(id))
                offset = lineStarts.getOrElse(last + 1) { text.length }
            }
            if (offset < text.length || isEmpty()) add(CardMarkdown(text.substring(offset)))
        }
    }

    private fun children(node: Node) = generateSequence(node.firstChild) { it.next }
}
