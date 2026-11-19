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
        val res = projectRoot().resolve("app/src/main/res")
        val forbidden = Regex("(?i)\\bmika\\b|мика|میکا|[\u5c9b\u5cf6]|\u5c0f\u6ee1|\u6f14\u793a|\\b(?:island|mingri)\\b")
        val arguments = Regex("%(?:[0-9]+\\$)?[sdf]")
        val default = mutableMapOf<String, List<String>>()
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val directories = res.listFiles().orEmpty().filter { it.name.startsWith("values") }.sortedBy { it.name }
        for (directory in directories) {
            for (file in directory.listFiles().orEmpty().filter { it.name.startsWith("strings") }) {
                val strings = builder.parse(file).getElementsByTagName("string")
                for (index in 0 until strings.length) {
                    val element = strings.item(index)
                    val key = element.attributes.getNamedItem("name").nodeValue
                    val value = element.textContent
                    assertFalse("${directory.name}/$key", forbidden.containsMatchIn(value))
                    val formats = arguments.findAll(value).map { it.value }.sorted().toList()
                    if (directory.name == "values") default[key] = formats
                    else if (key == "about_data_note" || key == "issue_body") assertEquals(default[key], formats)
                    if (key == "app_name") assertEquals("Super-Line", value)
                }
            }
        }
        assertTrue(default.containsKey("app_name"))
    }
}
