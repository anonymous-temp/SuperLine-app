package com.superline.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The upstream project's name must not reach the user or the model: no shipped string resource (every locale, every
 * resource type), no asset text and no model-facing prompt or skill text may carry it. The one licence notice the
 * Apache-2.0 terms ask for lives in the licences screen and the bundled licence texts, which are allowed.
 */
class BrandTracesTest {
    private val root = projectRoot()
    // Upper-case MIKA_* are environment-variable names the shell helper and sandbox read; they are identifiers, not words.
    private val name = Regex("Mika|米卡")
    private val textExtensions = setOf("md", "txt", "html", "js", "json", "py", "sh", "yml", "yaml", "xml", "css")

    private fun isAllowedLine(line: String) = "Copyright" in line && "Mika authors" in line

    @Test fun noStringResourceOfAnyLocaleNamesTheUpstreamProject() {
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val found = mutableListOf<String>()
        val res = root.resolve("app/src/main/res")
        for (dir in res.listFiles().orEmpty().filter { it.name.startsWith("values") }) {
            for (file in dir.listFiles().orEmpty().filter { it.extension == "xml" }) {
                val text = builder.parse(file).documentElement.textContent
                if (Regex("(?i)mika|米卡").containsMatchIn(text)) found += "${dir.name}/${file.name}"
            }
        }
        assertTrue("string resources that name the upstream project: $found", found.isEmpty())
    }

    @Test fun noAssetOrPromptTextNamesTheUpstreamProject() {
        val roots = listOf(
            root.resolve("app/src/main/assets"),
            root.resolve("core/src/main/resources"),
        )
        val found = mutableListOf<String>()
        for (base in roots) {
            for (file in base.walkTopDown().filter { it.isFile }) {
                val relative = file.relativeTo(base).path
                if (relative.startsWith("licenses/")) continue
                val isText = file.extension in textExtensions || file.name == "mika"
                if (!isText) continue
                file.useLines { lines ->
                    lines.forEachIndexed { i, line ->
                        if (name.containsMatchIn(line) && !isAllowedLine(line)) found += "${file.relativeTo(root).path}:${i + 1}"
                    }
                }
            }
        }
        assertTrue("asset or prompt text that names the upstream project: $found", found.isEmpty())
    }
}
