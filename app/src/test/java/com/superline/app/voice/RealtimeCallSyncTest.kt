package com.superline.app.voice

import com.superline.app.net.SuperlineHttpError
import com.superline.core.personal.RealtimeCallRecord
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeCallSyncTest {
    private class Memory(var calls: List<PendingRealtimeCall> = emptyList()) : PendingRealtimeCalls {
        override fun load() = calls
        override fun save(calls: List<PendingRealtimeCall>) { this.calls = calls }
    }

    private fun reply(id: String, status: String, turns: String = "[]"): JsonObject = Json.parseToJsonElement(
        """{"call":{"id":"$id","model":"m","started_at":"2026-12-02T10:00:00+08:00","ended_at":null,"status":"$status",""" +
            """"outcome":null,"turns":$turns},"server_time":"2026-12-02T10:05:00+08:00","today":"2026-12-02"}""",
    ).jsonObject

    @Test fun afterACallTheTranscriptIsFetchedUntilEndedThenWrittenOnce() = runBlocking {
        val store = Memory()
        val replies = ArrayDeque(listOf(
            reply("rtc_a", "live"),
            reply("rtc_a", "live"),
            reply("rtc_a", "ended", """[{"role":"user","text":"你好","at":"2026-12-02T10:00:01+08:00"}]"""),
        ))
        val pauses = mutableListOf<Long>()
        val sync = RealtimeCallSync(store, { replies.removeFirst() }, now = { 1_000L }, pause = { pauses += it })
        sync.add(PendingRealtimeCall("rtc_a", "conversation-1", 500L))
        val written = mutableListOf<Triple<String, RealtimeCallRecord, Long>>()
        assertTrue(sync.afterCall("rtc_a") { conversation, record, startedAt ->
            written += Triple(conversation, record, startedAt)
            true
        })
        assertEquals(listOf(RealtimeCallSync.RETRY_MS, RealtimeCallSync.RETRY_MS), pauses)
        assertEquals("conversation-1", written.single().first)
        assertEquals(500L, written.single().third)
        assertEquals("你好", written.single().second.turns.single().text)
        assertTrue(store.calls.isEmpty())
        // Nothing left: a second sync neither fetches nor writes.
        assertTrue(sync.afterCall("rtc_a") { _, _, _ -> throw AssertionError("written twice") })
    }

    @Test fun aCallStillLiveOrUnreachableIsWrittenAtTheNextLaunch() = runBlocking {
        val store = Memory()
        var fetches = 0
        val live = RealtimeCallSync(store, { fetches++; reply("rtc_b", "live") }, pause = {})
        live.add(PendingRealtimeCall("rtc_b", "conversation-1", System.currentTimeMillis()))
        assertFalse(live.afterCall("rtc_b") { _, _, _ -> true })
        assertEquals(RealtimeCallSync.AFTER_CALL_TRIES, fetches)
        assertEquals(listOf("rtc_b"), live.pendingIds())
        val offline = RealtimeCallSync(store, { throw IOException("offline") }, pause = {})
        assertFalse(offline.afterCall("rtc_b") { _, _, _ -> true })
        assertEquals(listOf("rtc_b"), offline.pendingIds())
        // At the next launch the server has closed it: written, and off the list.
        var written = 0
        RealtimeCallSync(store, { reply("rtc_b", "ended") }, pause = {}).resume { _, _, _ -> written++; true }
        assertEquals(1, written)
        assertTrue(store.calls.isEmpty())
    }

    @Test fun aCallTheServerDoesNotHaveIsDroppedAndAConversationNotReadyIsKept() = runBlocking {
        val store = Memory()
        val now = System.currentTimeMillis()
        val gone = RealtimeCallSync(store, { throw SuperlineHttpError(404) }, pause = {})
        gone.add(PendingRealtimeCall("rtc_c", "conversation-1", now))
        assertTrue(gone.afterCall("rtc_c") { _, _, _ -> true })
        assertTrue(store.calls.isEmpty())
        val notNow = RealtimeCallSync(store, { reply("rtc_d", "ended") }, pause = {})
        notNow.add(PendingRealtimeCall("rtc_d", "conversation-1", now))
        assertFalse(notNow.afterCall("rtc_d") { _, _, _ -> false })
        assertEquals(listOf("rtc_d"), notNow.pendingIds())
        // Older than the server keeps a call: dropped without asking.
        val old = RealtimeCallSync(store, { throw AssertionError("not fetched") }, now = { now + RealtimeCallSync.RETENTION_MS + 1 }, pause = {})
        assertTrue(old.afterCall("rtc_d") { _, _, _ -> true })
        assertTrue(store.calls.isEmpty())
        // An id that cannot stand in a path is never kept.
        old.add(PendingRealtimeCall("../calls", "conversation-1", now))
        assertTrue(store.calls.isEmpty())
    }

    @Test fun thePendingListSurvivesARestartAndAnUnreadableOneIsEmpty() {
        val calls = listOf(PendingRealtimeCall("rtc_1", "c1", 1L), PendingRealtimeCall("rtc_2", "c2", 2L))
        assertEquals(calls, decodePendingCalls(encodePendingCalls(calls)))
        assertTrue(decodePendingCalls("{not json").isEmpty())
        assertTrue(decodePendingCalls(null).isEmpty())
        assertEquals(listOf(calls[0]), decodePendingCalls(
            """[{"call_id":"rtc_1","conversation_id":"c1","started_at":1},{"call_id":"../x","conversation_id":"c","started_at":1},{"call_id":"rtc_3"}]""",
        ))
    }
}
