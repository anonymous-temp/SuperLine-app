package com.superline.app.composer

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.app.confirm.ConfirmChoice
import com.superline.app.confirm.ConfirmCoordinator
import com.superline.app.confirm.ConfirmJournal
import com.superline.app.confirm.LabDocuments
import com.superline.app.confirm.LabOutcome
import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class LabDocumentsTest {
    private val ref = "labprop_123456"
    private val cardId = "card_0123456789ab"
    private val file = "sample content".toRequestBody("image/jpeg".toMediaType())

    private fun MockWebServer.queueLab() {
        enqueue(json("""{"doc_id":"doc_1","proposal_id":"$ref","card_id":"$cardId","unmatched":[{"name":"其他"}],"elapsed_ms":7}"""))
        enqueue(json("""{"card_id":"$cardId","type":"confirm.labs","title":"核对结果","created_at":"2026-11-20T08:00:00+08:00",
            "data":{"proposal_id":"$ref","items":[{"name":"PSA","value":"0.03","unit":"ng/mL","ref_range":"0–4","date":"2026-11-19"}],
            "source":{"file_name":"report.jpg","pages":1}}}"""))
    }

    private fun MockWebServer.api() = LabDocuments(SuperlineClient(loopbackUrl("/").toString(), { FAKE_TOKEN }))
    private fun MockWebServer.uploadUrl() = loopbackUrl("/app/v1/uploads").toString()
    private fun json(value: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(value)

    private fun coordinator() = ConfirmCoordinator(
        { error("Lab cards should not use the booking API") },
        { _, _ -> error("Lab approval should not request a token") },
        object : ConfirmJournal {
            override fun requestId(key: String): String? = error("Unexpected journal read")
            override fun save(key: String, requestId: String) = error("Unexpected journal write")
            override fun complete(key: String) = error("Unexpected journal write")
            override fun declined(key: String): Boolean = error("Unexpected journal read")
            override fun decline(key: String) = error("Unexpected journal write")
        },
        waitMs = 3000,
    )

    @Test fun uploadFetchesTheLabCardAndOnlyExplicitApprovalCommitsOnce() = runBlocking {
        localServer().use { server ->
            server.queueLab()
            server.enqueue(json("""{"receipt":{"written":1,"fact_ids":["some-fact"]}}"""))
            val api = server.api()
            val proposal = api.recognise(server.uploadUrl(), "report.jpg", file)
            val coordinator = coordinator()
            val foreground = Any()
            coordinator.foreground(foreground, true)
            val result = async { coordinator.labs(proposal.summary) { api.commit(proposal) } }
            val card = withTimeout(2000) { coordinator.pending.filterNotNull().first() }
            assertEquals(2, server.requestCount)
            assertTrue(card.summary.lines.any { it.contains("PSA：0.03 ng/mL") })
            assertTrue(card.summary.lines.any { it.contains("未对应到病程项目：其他") })
            assertFalse(coordinator.decide(Any(), card.challenge, ConfirmChoice.Approve))
            assertTrue(coordinator.decide(foreground, card.challenge, ConfirmChoice.Approve))
            assertFalse(coordinator.decide(foreground, card.challenge, ConfirmChoice.Approve))
            assertEquals(LabOutcome.Written(1), result.await())
            assertNull(coordinator.pending.value)
            val posted = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("POST", posted.method)
            assertEquals("/app/v1/uploads", posted.path)
            assertEquals("Bearer $FAKE_TOKEN", posted.getHeader("Authorization"))
            val multipart = posted.body.readUtf8()
            assertTrue(multipart.contains("name=\"file\"; filename=\"report.jpg\""))
            assertTrue(multipart.contains("Content-Type: image/jpeg"))
            assertTrue(multipart.contains("sample content"))
            val fetched = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/app/v1/cards/$cardId", fetched.path)
            val commit = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/app/v1/confirm", commit.path)
            assertEquals("""{"kind":"labs","ref":"$ref","decision":"confirm"}""", commit.body.readUtf8())
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun declineDoesNotPostOrWriteEvenAfterAPreviousCardWasDisplayed() = runBlocking {
        localServer().use { server ->
            server.queueLab()
            val api = server.api()
            val proposal = api.recognise(server.uploadUrl(), "report.jpg", file)
            val coordinator = coordinator()
            val foreground = Any()
            coordinator.foreground(foreground, true)
            val result = async { coordinator.labs(proposal.summary) { api.commit(proposal) } }
            val card = withTimeout(2000) { coordinator.pending.filterNotNull().first() }
            assertTrue(coordinator.decide(foreground, card.challenge, ConfirmChoice.Decline))
            assertEquals(LabOutcome.Declined, result.await())
            assertFalse(coordinator.decide(foreground, card.challenge, ConfirmChoice.Approve))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun uploadFailureNeverOpensACardOrPostsAConfirmation() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503))
            val result = runCatching { server.api().recognise(server.uploadUrl(), "report.jpg", file) }
            assertEquals(503, (result.exceptionOrNull() as SuperlineHttpError).status)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun aCardForADifferentProposalCannotBeConfirmed() = runBlocking {
        localServer().use { server ->
            server.enqueue(json("""{"proposal_id":"$ref","card_id":"$cardId"}"""))
            server.enqueue(json("""{"card_id":"$cardId","type":"confirm.labs","data":{"proposal_id":"other"}}"""))
            val result = runCatching { server.api().recognise(server.uploadUrl(), "report.jpg", file) }
            assertTrue(result.isFailure)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun anUntrustedUploadUrlOrRedirectNeverReceivesTheDeviceToken() = runBlocking {
        localServer().use { server ->
            localServer().use { other ->
                val api = server.api()
                assertTrue(runCatching { api.recognise(other.uploadUrl(), "report.jpg", file) }.isFailure)
                assertEquals(0, server.requestCount)
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.uploadUrl()))
                assertTrue(runCatching { api.recognise(server.uploadUrl(), "report.jpg", file) }.isFailure)
                assertEquals(1, server.requestCount)
                assertEquals(0, other.requestCount)
            }
        }
    }
}
