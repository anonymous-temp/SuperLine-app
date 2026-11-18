package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class ServerClockRepositoryTest {
    @Test fun sequentialGenerationsRefreshAndRejectInconsistentDates() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val clock = ServerClockRepository(client::today)
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-18","server_time":"2026-11-18T08:00:00+08:00"}"""))
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-20","server_time":"2026-11-20T08:00:00+08:00"}"""))
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-18","server_time":"2026-11-20T08:00:00Z"}"""))
            val first = checkNotNull(clock.serverTime())
            assertTrue(first.prompt.contains("2026-11-18"))
            assertEquals("2026-11-18T08:00+08:00", first.serverAt.toString())
            val next = checkNotNull(clock.serverTime())
            assertEquals("2026-11-20", next.today.toString())
            assertEquals(next.today, next.serverAt?.toLocalDate())
            assertNull(clock.promptTime())
            repeat(3) { assertEquals("/app/v1/today", server.takeRequest().path) }
        }
    }
}
