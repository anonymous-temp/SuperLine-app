package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import java.io.IOException
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class ServerClockRepositoryTest {
    /** A monotonic clock the test moves by hand, and a server whose answers the test queues. */
    private class Fake(vararg answers: String?) {
        var elapsed = 1_000_000L
        val queue = ArrayDeque(answers.toList())
        var fetches = 0
        val clock = ServerClockRepository({
            fetches++
            val time = queue.removeFirstOrNull() ?: throw IOException("offline")
            ServerDate(time.substring(0, 10), time)
        }, { elapsed })

        fun advanceMinutes(minutes: Long) { elapsed += minutes * 60_000L }
    }

    @Test fun theFirstPromptAsksTheServer() = runBlocking {
        val fake = Fake("2026-11-18T08:00:00+08:00")
        val time = checkNotNull(fake.clock.serverTime())
        assertEquals(1, fake.fetches)
        assertEquals(LocalDate.parse("2026-11-18"), time.today)
        assertEquals("本轮服务端日期（今天）：2026-11-18，当前服务端时间：2026-11-18T08:00+08:00（上海时间）。", time.prompt)
    }

    @Test fun aReadingIsMovedOnByTheMonotonicClockAndReusedWithinTheInterval() = runBlocking {
        val fake = Fake("2026-11-18T08:00:00+08:00", "2026-11-18T08:10:02+08:00")
        fake.clock.serverTime()
        fake.advanceMinutes(9)
        fake.elapsed += 30_000
        val later = checkNotNull(fake.clock.serverTime())
        assertEquals(1, fake.fetches)
        assertEquals(OffsetDateTime.parse("2026-11-18T08:09:30+08:00"), later.serverAt)
        // Seconds stay out of the prompt line, so the steps of one turn send the same text.
        assertTrue(later.prompt, "当前服务端时间：2026-11-18T08:09+08:00（" in later.prompt)
        fake.elapsed += 30_000
        val refreshed = checkNotNull(fake.clock.serverTime())
        assertEquals(2, fake.fetches)
        assertEquals(OffsetDateTime.parse("2026-11-18T08:10:02+08:00"), refreshed.serverAt)
    }

    @Test fun theDateRollsOverAtMidnightInShanghai() = runBlocking {
        val fake = Fake("2026-11-18T23:59:30+08:00")
        assertEquals(LocalDate.parse("2026-11-18"), fake.clock.serverTime()?.today)
        fake.elapsed += 45_000
        val next = checkNotNull(fake.clock.serverTime())
        assertEquals(1, fake.fetches)
        assertEquals(LocalDate.parse("2026-11-19"), next.today)
        assertTrue(next.prompt, next.prompt.startsWith("本轮服务端日期（今天）：2026-11-19，当前服务端时间：2026-11-19T00:00+08:00"))
    }

    @Test fun aFailedRefreshKeepsTheLastReadingAndWaitsAnotherInterval() = runBlocking {
        val fake = Fake("2026-11-18T08:00:00+08:00")
        fake.clock.serverTime()
        fake.advanceMinutes(10)
        val kept = checkNotNull(fake.clock.serverTime())
        assertEquals(2, fake.fetches)
        assertEquals(OffsetDateTime.parse("2026-11-18T08:10:00+08:00"), kept.serverAt)
        fake.advanceMinutes(5)
        assertEquals(OffsetDateTime.parse("2026-11-18T08:15:00+08:00"), fake.clock.serverTime()?.serverAt)
        assertEquals(2, fake.fetches)
    }

    @Test fun withoutAnyReadingEveryPromptAsksAndGetsNothingWhileOffline() = runBlocking {
        val fake = Fake()
        assertNull(fake.clock.serverTime())
        assertNull(fake.clock.promptTime())
        assertEquals(2, fake.fetches)
    }

    @Test fun aReadingFromAnotherReplySavesTheRequest() = runBlocking {
        val fake = Fake()
        fake.clock.observe(ServerDate("2026-11-20", "2026-11-20T10:00:00+08:00"))
        fake.advanceMinutes(3)
        assertEquals(OffsetDateTime.parse("2026-11-20T10:03:00+08:00"), fake.clock.serverTime()?.serverAt)
        assertEquals(0, fake.fetches)
    }

    @Test fun theTodayRouteFeedsTheClockAndAnInconsistentAnswerKeepsTheLastReading() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            var elapsed = 0L
            val clock = ServerClockRepository(client::today, { elapsed })
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-18","server_time":"2026-11-18T08:00:00+08:00"}"""))
            server.enqueue(MockResponse().setBody("""{"today":"2026-11-18","server_time":"2026-11-20T08:00:00Z"}"""))
            val first = checkNotNull(clock.serverTime())
            assertEquals("2026-11-18T08:00+08:00", first.serverAt.toString())
            elapsed += ServerClockRepository.REFRESH_MS
            val next = checkNotNull(clock.serverTime())
            assertEquals(LocalDate.parse("2026-11-18"), next.today)
            assertEquals("2026-11-18T08:10+08:00", next.serverAt.toString())
            repeat(2) { assertEquals("/app/v1/today", server.takeRequest().path) }
        }
    }
}
