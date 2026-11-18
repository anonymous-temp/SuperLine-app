package com.superline.app.memory

import com.superline.app.net.SuperlineClient
import com.superline.core.personal.PersonalOutboxTurn
import com.superline.core.personal.PersonalTurnPart
import com.wangzan101.mika.core.cap.mcp.*
import com.wangzan101.mika.core.personal.PersonalMessage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ServerPersonalMemoryTest {
    @Test fun usesServerOpeningRememberAndRecallWithTheActualExplicitMessage() = runBlocking {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val memory = ServerPersonalMemory({ true }, { "subject" }) { name, args ->
            calls += name to args
            val data = when (name) {
                "mem_open" -> """{"address_as":"周叔","habits":["周四上午"],"ignored":"injected"}"""
                "mem_recall" -> """{"items":[{"line_id":"mem:1","text":"周四上午","original":"这句话不用放到提示中"}]}"""
                else -> """{"status":"remembered","line_id":"mem:1"}"""
            }
            McpResult("""{"ok":true,"data":$data}""")
        }
        val quote = "以后复诊都约周四上午，记住"
        val users = listOf(PersonalMessage("a", "user", quote, 1), PersonalMessage("b", "user", "今天下雨", 2))
        assertTrue(memory.open().contains("周叔"))
        assertFalse(memory.open().contains("injected"))
        val saved = memory.remember("复诊约周四上午", users)
        assertTrue(saved.startsWith("已记住"))
        assertFalse(saved.contains("mem:"))
        memory.remember("复诊约周四上午", users)
        assertEquals(quote, calls[2].second["source_text"]?.jsonPrimitive?.content)
        assertEquals(calls[2].second["request_id"], calls[3].second["request_id"])
        val recalled = memory.recall("周四".repeat(100))
        assertTrue(recalled.contains("周四上午"))
        assertFalse(recalled.contains("这句话不用放到提示中"))
        assertEquals(120, calls.last().second["query"]?.jsonPrimitive?.content?.length)
        assertEquals(8, calls.last().second["limit"]?.jsonPrimitive?.int)
    }

    @Test fun switchExplicitRequestAndUnavailableNeverFallBackToLocalMemory() = runBlocking {
        var enabled = false
        var calls = 0
        val memory = ServerPersonalMemory({ enabled }, { "subject" }) { _, _ ->
            calls++
            McpResult("""{"ok":false,"error":{"code":"unavailable"}}""", true)
        }
        val user = PersonalMessage("a", "user", "记住我喜欢周四上午", 1)
        assertTrue(memory.open().contains("关闭"))
        assertTrue(memory.recall("周四").contains("关闭"))
        assertTrue(memory.remember("周四", listOf(user)).contains("关闭"))
        assertEquals(0, calls)
        enabled = true
        assertTrue(memory.remember("周四", listOf(user.copy(text = "别记住这句"))).contains("明确"))
        assertTrue(memory.remember("周四", listOf(user.copy(role = "assistant"))).contains("明确"))
        assertEquals(0, calls)
        assertTrue(memory.open().contains("现在取不到"))
        assertTrue(memory.remember("我喜欢周四上午", listOf(user)).contains("现在取不到"))
        assertTrue(memory.recall("周四").contains("现在取不到"))
        assertEquals(3, calls)
    }

    @Test fun turnsEndpointKeepsRequestPendingWhenMemoryIsUnavailableDespiteHttp202() = runBlocking {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val client = SuperlineClient(server.url("/").toString(), { "fake-device" })
            val turn = PersonalOutboxTurn("private-owner", "turn-fixed-123", listOf(
                PersonalTurnPart("user", "我说的话", "2026-11-18T09:00:00+08:00"),
                PersonalTurnPart("assistant", "小茵的回复", "2026-11-18T09:00:01+08:00"),
            ))
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"accepted":true,"memory_unavailable":true}"""))
            assertFalse(client.submitTurn(turn))
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"accepted":true,"kept":1}"""))
            assertTrue(client.submitTurn(turn))
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertEquals("POST", first.method)
            assertEquals("/app/v1/turns", first.path)
            assertEquals("Bearer fake-device", first.getHeader("Authorization"))
            val body = first.body.readUtf8()
            assertEquals(body, second.body.readUtf8())
            val json = Json.parseToJsonElement(body).jsonObject
            assertEquals(setOf("request_id", "turn"), json.keys)
            assertEquals("turn-fixed-123", json["request_id"]?.jsonPrimitive?.content)
            assertEquals(listOf("user", "assistant"), json["turn"]?.jsonArray?.map { it.jsonObject["role"]?.jsonPrimitive?.content })
        }
    }

}
