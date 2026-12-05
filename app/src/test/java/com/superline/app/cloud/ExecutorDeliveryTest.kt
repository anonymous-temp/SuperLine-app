package com.superline.app.cloud

import com.superline.app.net.SuperlineHttpError
import com.superline.core.cloud.CloudStep
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class ExecutorDeliveryTest {
    @Test fun lostClaimsAndResultsReplayFromTheJournalWithoutReexecuting() = runTest {
        val id = "err_0123456789abcdef"
        var pending: ExecutorDelivery? = ExecutorDelivery(id)
        val claims = mutableListOf<String>()
        val reports = mutableListOf<Pair<String, JsonObject>>()
        val result = buildJsonObject { put("status", "completed"); put("result", "done") }
        var runs = 0
        suspend fun attempt() = deliverExecutorStep(checkNotNull(pending),
            persist = { pending = it },
            claim = {
                claims += it
                if (claims.size == 1) throw IOException("claim response lost")
                CloudStep(it, "goal", "title", "", 60, 60, CloudStep.FrameSpec())
            },
            execute = { _, _ -> runs++; result },
            recover = { error("Should use the saved result") },
            reset = {},
            finish = { errand, body ->
                assertEquals(body, pending?.result)
                reports += errand to body
                if (reports.size <= 4) throw IOException("finish response lost")
            },
        )

        repeat(5) {
            try {
                attempt()
                fail("Expected a network failure")
            } catch (_: IOException) {
                assertEquals(id, pending?.errand)
            }
        }
        attempt()
        assertEquals(listOf(id, id), claims)
        assertEquals(1, runs)
        assertEquals(List(5) { id to result }, reports)
        assertNull(pending)
    }

    @Test fun aDefinitivelyGoneErrandClearsTheSavedResult() = runTest {
        val saved = ExecutorDelivery("err_0123456789abcdef", "conversation", JsonObject(emptyMap()))
        var pending: ExecutorDelivery? = saved
        deliverExecutorStep(saved, { pending = it }, { error("No claim") }, { _, _ -> error("No execution") },
            { error("No recovery") }, {}, { _, _ -> throw SuperlineHttpError(404) })
        assertNull(pending)
    }
}
