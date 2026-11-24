package com.superline.app.confirm

import com.superline.app.net.ManagedProxyModel
import com.wangzan101.mika.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ConfirmationPrivacyTest {
    @Test fun toolNamesAreHiddenInFinalAndStreamAndTheModelsWordsAreKept() = runBlocking {
        val name = "mcp_superline__booking_propose"
        val words = "方案已经放在确认卡上"
        val delegate = object : StreamingChatModel {
            override val capabilities = Capabilities(true, false, 4096, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
                ModelReply(listOf(Part.Text("$name $words")), StopReason.EndTurn, null)
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>,
                onText: (String) -> Unit): ModelReply {
                for (i in 1..name.length) onText(name.take(i))
                onText("$name $words")
                return complete(system, messages, tools)
            }
        }
        val seen = mutableListOf<String>()
        val model = ManagedProxyModel(delegate)
        val reply = model.completeStreaming("", emptyList(), emptyList()) { seen += it }
        seen += reply.parts.filterIsInstance<Part.Text>().single().text
        seen += model.complete("", emptyList(), emptyList()).parts.filterIsInstance<Part.Text>().single().text
        assertTrue(seen.all { "mcp_" !in it })
        assertEquals(3, seen.count { it.endsWith(words) })
    }

    @Test fun modelAndPersistablePartsContainNeitherForgedArgumentsNorEchoedCredentials() = runBlocking {
        val token = "cfm_" + "F".repeat(32)
        val args = """{"confirm_token":"forged-value","proposal_id":"prop_123456789abc","reason":"$token"}"""
        val message = Message(Role.Assistant, listOf(Part.ToolCall("id", "booking_submit", args)), Author.Mika)
        val parts = message.parts + listOf(Part.Text("引用 $token"), Part.Thinking(token),
            Part.ToolResult("id", """{"confirm_token":"forged-value","message":"$token"}""", true))
        var modelInput = ""
        val delegate = object : StreamingChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 4096, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                modelInput = system + Json.encodeToString(messages) + tools.toString()
                return ModelReply(parts, StopReason.ToolUse, null)
            }
            override suspend fun completeStreaming(
                system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
            ): ModelReply {
                onText("引用 ${token.take(12)}")
                onText("引用 $token")
                return complete(system, messages, tools)
            }
        }
        val visible = mutableListOf<String>()
        val reply = ManagedProxyModel(delegate).completeStreaming(token, listOf(message), listOf(
            ToolSpec("booking_submit", "提交", """{"properties":{"confirm_token":{}},"required":["confirm_token"]}"""),
        )) { visible += it }
        val persisted = Json.encodeToString(reply.parts)
        for (surface in listOf(modelInput, persisted, visible.joinToString())) {
            assertFalse(token in surface || "forged-value" in surface || "confirm_token" in surface)
        }
        assertFalse(token.take(12) in visible.first())
        assertTrue("prop_123456789abc" in persisted)
    }
}
