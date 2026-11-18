package com.superline.app.confirm

import com.superline.core.mcp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ConfirmCoordinatorTest {
    private val run = ConfirmRun("run", "conversation")
    private val op = ConfirmOperation(ConfirmKind.Trial, "SLT-0007", "request-1234")
    private val summary = ConfirmSummary("试验", listOf("逐条核对"), "同意核对")
    private val owner = Any()

    @Test fun declineStaleDoubleTapAndBackgroundCannotMint() = runBlocking {
        val decisions = mutableListOf<Boolean>()
        val coordinator = coordinator(decisions)
        assertTrue(coordinator.await(run, op) is ConfirmGrant.Blocked)
        coordinator.foreground(owner, true)
        val waiting = async { coordinator.await(run, op) }
        val pending = coordinator.pending.filterNotNull().first()
        assertTrue(decisions.isEmpty())
        assertFalse(coordinator.decide(owner, "old", ConfirmChoice.Approve))
        coordinator.foreground(owner, false)
        assertFalse(coordinator.decide(owner, pending.challenge, ConfirmChoice.Approve))
        coordinator.foreground(owner, true)
        assertTrue(coordinator.decide(owner, pending.challenge, ConfirmChoice.Decline))
        assertFalse(coordinator.decide(owner, pending.challenge, ConfirmChoice.Approve))
        assertEquals(ConfirmGrant.Declined, waiting.await())
        assertEquals(listOf(false), decisions)
        assertEquals(ConfirmGrant.Declined, coordinator.await(run, op))
        assertNull(coordinator.pending.value)
    }

    @Test fun changedSummaryAndTimeoutInvalidateTheButton() = runBlocking {
        val decisions = mutableListOf<Boolean>()
        var latest = summary
        val coordinator = coordinator(decisions, 1000L) { latest }
        coordinator.foreground(owner, true)
        val waiting = async { coordinator.await(run, op) }
        val pending = coordinator.pending.filterNotNull().first()
        latest = summary.copy(title = "另一项试验")
        assertTrue(coordinator.decide(owner, pending.challenge, ConfirmChoice.Approve))
        assertTrue(waiting.await() is ConfirmGrant.Blocked)
        assertTrue(decisions.isEmpty())
        val expiring = async { coordinator.await(run, op) }
        val old = coordinator.pending.filterNotNull().first()
        assertTrue(expiring.await() is ConfirmGrant.Blocked)
        assertFalse(coordinator.decide(owner, old.challenge, ConfirmChoice.Approve))
        assertTrue(decisions.isEmpty())
    }

    @Test fun ambiguousAttemptSurvivesCoordinatorRestartWithSameRequestId() = runBlocking {
        val journal = InMemoryConfirmJournal()
        val decisions = mutableListOf<Boolean>()
        val first = coordinator(decisions, journal = journal)
        first.foreground(owner, true)
        val pending = async { first.await(run, op) }
        assertTrue(first.decide(owner, first.pending.filterNotNull().first().challenge, ConfirmChoice.Approve))
        val original = pending.await() as ConfirmGrant.Approved
        assertEquals("request-1234", original.requestId)
        val restarted = coordinator(decisions, journal = journal)
        restarted.foreground(owner, true)
        val retry = async { restarted.await(ConfirmRun("another", "conversation"), op.copy(suggestedRequestId = "new-request")) }
        val card = restarted.pending.filterNotNull().first()
        assertTrue(card.previousAttempt)
        assertEquals(listOf(true), decisions)
        assertTrue(restarted.decide(owner, card.challenge, ConfirmChoice.Approve))
        assertEquals(original.requestId, (retry.await() as ConfirmGrant.Approved).requestId)
    }

    @Test fun recoveredTrialChecksItsResultBeforeIssuingAnotherCard() = runBlocking {
        val journal = InMemoryConfirmJournal().apply { save("trial:SLT-0007", "request-previous") }
        var checks = 0
        val coordinator = ConfirmCoordinator({ summary }, { _, _ -> error("unexpected mint") }, journal,
            recoverTrial = {
                assertEquals(op, it)
                checks++
                if (checks == 1) TrialRecovery.Unknown else TrialRecovery.Submitted
            },
        )
        coordinator.foreground(owner, true)
        assertTrue((coordinator.await(run, op) as ConfirmGrant.Blocked).feedback.contains("正在核对"))
        assertTrue((coordinator.await(run, op) as ConfirmGrant.Blocked).feedback.contains("已在核对"))
        assertEquals(2, checks)
        assertNull(journal.requestId("trial:SLT-0007"))
        assertNull(coordinator.pending.value)
    }

    @Test fun appApiFetchesIndependentSummaryAndMintsOnlyOnExplicitDecision() = runBlocking {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val api = ConfirmApi(com.superline.app.net.SuperlineClient(server.url("/").toString(), { "fake-device" }))
            val token = "cfm_" + "A".repeat(32)
            val op = ConfirmOperation(ConfirmKind.Proposal, "prop_a23456789abc", "request-0123")
            server.enqueue(MockResponse().setBody("""{
                "proposal_id":"prop_a23456789abc","status":"held","expires_at":"2026-11-18T09:30:00+08:00",
                "server_time":"2026-11-18T09:00:00+08:00","total_on_site_min_est":42,
                "what_happens":"请按时到院","items":[{"label":"抽血","date":"2026-11-19","time":"08:00","place":"临江医院","prep":"空腹"}]
            }"""))
            val summary = api.summary(op) as ConfirmSummary
            assertTrue(summary.lines.any { "空腹" in it })
            val get = server.takeRequest()
            assertEquals("/app/v1/proposals/prop_a23456789abc", get.path)
            assertEquals("Bearer fake-device", get.getHeader("Authorization"))
            assertEquals(1, server.requestCount)
            server.enqueue(MockResponse().setBody("""{"confirm_token":"$token"}"""))
            assertEquals(token, api.decide(op, true))
            val post = server.takeRequest()
            assertEquals("/app/v1/confirm", post.path)
            assertEquals("POST", post.method)
            assertEquals("""{"kind":"proposal","ref":"prop_a23456789abc","decision":"confirm"}""", post.body.readUtf8())
        }
    }

    private fun coordinator(
        decisions: MutableList<Boolean>,
        timeout: Long = 5000,
        journal: ConfirmJournal = InMemoryConfirmJournal(),
        load: () -> ConfirmSummary = { summary },
    ) = ConfirmCoordinator({ load() }, { _, approved ->
        decisions += approved
        "cfm_" + "Q".repeat(32)
    }, journal, timeout)
}

private class InMemoryConfirmJournal : ConfirmJournal {
    private val attempts = mutableMapOf<String, String>()
    override fun requestId(key: String) = attempts[key]
    override fun save(key: String, requestId: String) { attempts[key] = requestId }
    override fun complete(key: String) { attempts.remove(key) }
}
