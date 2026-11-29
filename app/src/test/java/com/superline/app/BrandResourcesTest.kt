package com.superline.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import javax.xml.parsers.DocumentBuilderFactory

internal fun projectRoot(): File = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
    .first { it.resolve("superline-docs/MAP.md").isFile }

class BrandResourcesTest {
    @Test fun xiaoyinPortraitIsPackagedAsADensityIndependentPng() {
        val res = projectRoot().resolve("app/src/main/res")
        val png = ByteBuffer.wrap(res.resolve("drawable-nodpi/xiaoyin_avatar.png").readBytes())
        assertEquals(0x89504e470d0a1a0aUL.toLong(), png.getLong(0))
        assertEquals(0x49484452, png.getInt(12)) // IHDR
        assertEquals(512, png.getInt(16))
        assertEquals(512, png.getInt(20))
        assertFalse(res.resolve("drawable/xiaoyin_avatar.xml").exists())
    }

    @Test fun allLocalesUseProductBrandAndKeepFormatArguments() {
        val root = projectRoot()
        val stock = root.resolve("app/src/main/res")
        val managed = root.resolve("app/build/generated/superline/main-res")
        val upstream = Regex("(?i)Mika|米卡|мика|میکا")
        val url = Regex("https?://[^\\s<]+")
        val arguments = Regex("%(?:[0-9]+\\$)?[sdf]")
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()

        fun strings(file: File): Map<String, String> {
            val nodes = builder.parse(file).getElementsByTagName("string")
            return (0 until nodes.length).associate { index ->
                val element = nodes.item(index)
                element.attributes.getNamedItem("name").nodeValue to element.textContent
            }
        }

        val files = stock.walkTopDown().filter {
            it.isFile && it.parentFile.name.startsWith("values") && it.name.startsWith("strings") && it.extension == "xml"
        }.toList()
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val relative = file.relativeTo(stock)
            val original = strings(file)
            val packaged = strings(managed.resolve(relative))
            assertEquals(relative.path, original.keys, packaged.keys)
            for ((key, value) in packaged) {
                val expected = arguments.findAll(original.getValue(key)).map { it.value }.toList()
                val actual = arguments.findAll(value).map { it.value }.toList()
                assertEquals("${relative.path}/$key", expected, actual)
                if (relative.invariantSeparatorsPath == "values/strings_superline_medical.xml" &&
                    key == "superline_license_attribution"
                ) {
                    assertEquals("基于开源项目 Mika（Apache-2.0）", value)
                } else {
                    assertFalse("${relative.path}/$key", upstream.containsMatchIn(url.replace(value, "")))
                }
                assertFalse("$relative/$key", "小茵" in value || "Super-Line" in value)
                if (key == "app_name") assertEquals("superline", value)
            }
        }
    }
}
