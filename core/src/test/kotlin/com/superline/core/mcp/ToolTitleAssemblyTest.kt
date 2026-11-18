package com.superline.core.mcp

import com.wangzan101.mika.core.cap.mcp.McpCapability
import com.wangzan101.mika.core.cap.mcp.McpConnection
import com.wangzan101.mika.core.cap.mcp.McpEndpoint
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.cap.mcp.mcpToolDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolTitleAssemblyTest {
    @Test fun descriptorTitlesFollowTheNamesActuallyExposedToTheModel() {
        val long = "very_long_${"tool".repeat(20)}"
        val tools = listOf(
            """{"name":"$long","title":"读报告"}""",
            """{"name":"same_a","annotations":{"title":"查预约"}}""",
            """{"name":"same-a","title":"读账本","annotations":{"title":"不用这个标题"}}""",
        ).map { mcpToolDescriptor(Json.parseToJsonElement(it).jsonObject) }
        val endpoint = object : McpEndpoint {
            override val serverId = "superline"
            override fun tools() = tools
            override suspend fun call(name: String, arguments: JsonObject): McpResult = error("No call expected")
        }
        val registered = mutableListOf<Triple<String, String, String?>>()
        val capability = McpCapability(McpConnection(endpoint, onToolTitle = { assigned, original, title ->
            registered += Triple(assigned, original, title)
        }), "mcp:superline")
        val actual = capability.tools().map { it.def.name }
        assertEquals(actual, registered.map { it.first })
        assertEquals(listOf(long, "same_a", "same-a"), registered.map { it.second })
        assertEquals(listOf("读报告", "查预约", "读账本"), registered.map { it.third })
        assertEquals(3, actual.toSet().size)
        assertTrue(actual.all { it.length <= 64 })
    }
}
