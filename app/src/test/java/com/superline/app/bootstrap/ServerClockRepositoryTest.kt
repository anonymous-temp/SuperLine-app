package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ServerClockRepositoryTest {
    @Test fun sequentialGenerationsRefreshAndRejectInconsistentDates() = runBlocking {
        MockWebServer().use { server ->
            val client = SuperlineClient(server.url("/").toString(), { FAKE_TOKEN })
            val clock = ServerClockRepository(client::today)
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-18","server_time":"2026-11-18T08:00:00+08:00"}"""))
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-20","server_time":"2026-11-20T08:00:00+08:00"}"""))
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-18","server_time":"2026-11-20T08:00:00Z"}"""))
            assertTrue(clock.promptTime()!!.contains("2026-11-18"))
            assertTrue(clock.promptTime()!!.contains("2026-11-20"))
            assertNull(clock.promptTime())
            repeat(3) { assertEquals("/app/v1/today", server.takeRequest().path) }
        }
    }
}
