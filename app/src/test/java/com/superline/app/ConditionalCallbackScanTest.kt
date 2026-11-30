package com.superline.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A plain callback written inside `if (…) ({ … }) else null` as a composable argument is memoized under the same group key
 * as the next memoized callback. When the condition changes while the screen is shown, it reads the neighbour's slots:
 * the 1.0.3 crash on Android 16 (ClassCastException at MainActivity.kt:939) and, silently, a wrong click handler.
 * Write `{ … }.takeIf { condition }` or make the callback before choosing.
 */
class ConditionalCallbackScanTest {
    private val composableSlots = setOf("supportingText", "dismissButton", "right", "sideContent", "taskProgress", "title", "text", "icon", "leadingIcon", "trailingIcon", "options", "buttons")
    private val start = Regex("""\b(\w+) = if \(""")
    private val withParameters = Regex("""^\s*[\w, ]+->""")
    private val composableContent = Regex("""\b(Text|TextButton|Icon|Row|Column|Box)\(""")

    @Test fun noCallbackIsWrittenInsideAnIfExpression() {
        val root = projectRoot().resolve("app/src/main/java")
        val found = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                line.takeIf { offending(it) }?.let { "${file.relativeTo(root)}:${index + 1}" }
            }
        }.toList()
        assertEquals(emptyList<String>(), found)
    }

    private fun offending(line: String): Boolean = start.findAll(line).any { match ->
        if (match.groupValues[1] in composableSlots) return@any false
        val conditionEnd = closing(line, match.range.last, '(', ')') ?: return@any false
        if (!line.startsWith(" ({", conditionEnd + 1)) return@any false
        val bodyStart = conditionEnd + 3
        val body = closing(line, bodyStart, '{', '}')?.let { line.substring(bodyStart + 1, it) } ?: line.substring(bodyStart + 1)
        !withParameters.containsMatchIn(body) && !composableContent.containsMatchIn(body)
    }

    private fun closing(line: String, from: Int, open: Char, close: Char): Int? {
        var depth = 0
        for (i in from until line.length) {
            if (line[i] == open) depth++ else if (line[i] == close && --depth == 0) return i
        }
        return null
    }
}
