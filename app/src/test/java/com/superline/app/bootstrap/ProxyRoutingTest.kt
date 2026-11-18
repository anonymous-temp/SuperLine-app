package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ProxyRoutingTest {
    @Test fun realAdapterSendsJsonSseAndToolsToThePinnedProxy() = runBlocking {
        MockWebServer().use { server ->
            val client = SuperlineClient(server.url("/").toString(), { FAKE_TOKEN })
            val model = client.model("deepseek-flash")
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"你好"},"finish_reason":"stop"}]}"""))
            assertEquals(listOf(Part.Text("你好")), model.complete("system", emptyList(), emptyList()).parts)
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"你好\"}}]}\n\ndata: [DONE]\n\n"
            ))
            val chunks = mutableListOf<String>()
            model.completeStreaming("system", emptyList(), emptyList()) { chunks.add(it) }
            assertEquals("你好", chunks.joinToString(""))
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"tool_calls":[{"id":"call1","type":"function","function":{"name":"today","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""))
            val reply = model.complete("system", emptyList(), listOf(ToolSpec("today", "Read date", "{}")))
            assertTrue(reply.parts.any { it is Part.ToolCall })
            repeat(3) { index ->
                val request = server.takeRequest()
                assertEquals("POST", request.method)
                assertEquals("/v1/chat/completions", request.path)
                assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
                val body = request.body.readUtf8()
                assertTrue(body.contains("deepseek-flash"))
                if (index == 1) assertTrue(body.contains("\"stream\":true"))
                if (index == 2) assertTrue(body.contains("\"tools\""))
            }
        }
    }

    @Test fun proxyFailureAndRedirectNeverUseAnotherOrigin() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { other ->
                val client = SuperlineClient(server.url("/").toString(), { FAKE_TOKEN })
                val model = client.model("deepseek-flash")
                server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/v1/chat/completions")))
                server.enqueue(MockResponse().setResponseCode(429))
                repeat(2) { assertTrue(runCatching { model.complete("system", emptyList(), emptyList()) }.isFailure) }
                assertEquals(0, other.requestCount)
                assertEquals(2, server.requestCount)
            }
        }
    }
}
