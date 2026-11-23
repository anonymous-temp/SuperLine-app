package com.superline.app.composer

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.bootstrap
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.app.confirm.ConfirmChoice
import com.superline.app.confirm.ConfirmCoordinator
import com.superline.app.confirm.ConfirmJournal
import com.superline.app.confirm.LabDocuments
import com.superline.app.confirm.LabDecline
import com.superline.app.confirm.LabDeclines
import com.superline.app.confirm.LabOutcome
import com.superline.app.confirm.LabReceipt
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

    private fun MockWebServer.queueLab(writableCount: Int = 1) {
        enqueue(json("""{"doc_id":"doc_1","proposal_id":"$ref","card_id":"$cardId","unmatched":[{"name":"其他"}],"elapsed_ms":7}"""))
        enqueue(json("""{"card_id":"$cardId","type":"confirm.labs","title":"核对结果","created_at":"2026-11-20T08:00:00+08:00",
            "data":{"proposal_id":"$ref","writable_count":$writableCount,"items":[
                {"name":"PSA","value":"0.03","unit":"ng/mL","ref_range":"0–4","date":"2026-11-19","writable":${writableCount > 0},"reason":"missing_date"},
                {"name":"血糖","value":"5","writable":false,"reason":"unit_mismatch"}],
            "source":{"file_name":"report.jpg","pages":1}}}"""))
    }

    private val journal = mutableMapOf<String, Map<String, LabDecline>>()
    private fun MockWebServer.api() = LabDocuments(
        SuperlineClient(loopbackUrl("/").toString(), { FAKE_TOKEN }),
        LabDeclines({ journal[it].orEmpty() }, { owner, records -> journal[owner] = records }),
    )
    private suspend fun LabDocuments.read(url: String, active: () -> Boolean = { true }) =
        recognise(url, file, "patient", "digest", active)
    private fun MockWebServer.uploadUrl() = loopbackUrl("/app/v1/uploads").toString()
    private fun json(value: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(value)

    private fun coordinator(timeoutMs: Long = 3000) = ConfirmCoordinator(
        { error("Lab cards should not use the booking API") },
        { _, _ -> error("Lab approval should not request a token") },
        object : ConfirmJournal {
            override fun requestId(key: String): String? = error("Unexpected journal read")
            override fun save(key: String, requestId: String) = error("Unexpected journal write")
            override fun complete(key: String) = error("Unexpected journal write")
            override fun declined(key: String): Boolean = error("Unexpected journal read")
            override fun decline(key: String) = error("Unexpected journal write")
        },
        waitMs = timeoutMs,
    )

    @Test fun uploadFetchesTheLabCardAndOnlyExplicitApprovalCommitsOnce() = runBlocking {
        localServer().use { server ->
            server.queueLab()
            server.enqueue(json("""{"receipt":{"written":2,"written_items":1,"derived_facts":1,"fact_ids":["some-fact","derived"]}}"""))
            val api = server.api()
            val proposal = api.read(server.uploadUrl()) as LabDocuments.Proposal.Pending
            val coordinator = coordinator()
            val foreground = Any()
            coordinator.foreground(foreground, true)
            val result = async { coordinator.labs(proposal.summary) { api.commit(proposal) { true } } }
            val card = withTimeout(2000) { coordinator.pending.filterNotNull().first() }
            assertEquals(2, server.requestCount)
            assertTrue(card.summary.lines.any { it.contains("PSA：0.03 ng/mL") })
            assertTrue(card.summary.lines.any { it.contains("会记下") })
            assertTrue(card.summary.lines.any { it.contains("这项先不记：单位对不上") })
            assertFalse(coordinator.decide(Any(), card.challenge, ConfirmChoice.Approve))
            assertTrue(coordinator.decide(foreground, card.challenge, ConfirmChoice.Approve))
            assertFalse(coordinator.decide(foreground, card.challenge, ConfirmChoice.Approve))
            assertEquals(LabOutcome.Written(LabReceipt(1, 1, 2)), result.await())
            assertNull(coordinator.pending.value)
            val posted = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("POST", posted.method)
            assertEquals("/app/v1/uploads", posted.path)
            assertEquals("Bearer $FAKE_TOKEN", posted.getHeader("Authorization"))
            val multipart = posted.body.readUtf8()
            assertTrue(Regex("filename=\"lab-[a-f0-9-]{36}\\.jpg\"").containsMatchIn(multipart))
            assertFalse(multipart.contains("report.jpg"))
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

    private suspend fun LabDocuments.declineOnce(server: MockWebServer, coordinator: ConfirmCoordinator): LabDocuments.Proposal.Pending {
        val proposal = read(server.uploadUrl()) as LabDocuments.Proposal.Pending
        val foreground = Any()
        coordinator.foreground(foreground, true)
        val result = kotlinx.coroutines.coroutineScope {
            val outcome = async {
                coordinator.labs(proposal.summary, persistDecline = {
                    recordDecline("patient", proposal.digest, proposal.ref)
                }) { error("Unexpected approval") }
            }
            val card = withTimeout(2000) { coordinator.pending.filterNotNull().first() }
            assertTrue(coordinator.decide(foreground, card.challenge, ConfirmChoice.Decline))
            outcome.await()
        }
        assertEquals(LabOutcome.Declined, result)
        return proposal
    }

    @Test fun offlineDeclineIsRetriedUntilTheServerAcknowledgesIt() = runBlocking {
        localServer().use { server ->
            server.queueLab()
            val api = server.api()
            api.declineOnce(server, coordinator())
            server.enqueue(MockResponse().setResponseCode(503))
            api.syncDeclines("patient") { true }
            val restarted = server.api()
            server.enqueue(json("""{"decision":"decline","receipt":{"written":0,"fact_ids":[]}}"""))
            restarted.syncDeclines("patient") { true }
            restarted.syncDeclines("patient") { true }
            repeat(2) { assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            repeat(2) {
                val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("/app/v1/confirm", request.path)
                assertEquals("""{"kind":"labs","ref":"$ref","decision":"decline"}""", request.body.readUtf8())
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun theSamePhotoSentAgainAfterADeclineIsRecognisedAgainWithANewConfirmation() = runBlocking {
        localServer().use { server ->
            server.queueLab()
            val api = server.api()
            api.declineOnce(server, coordinator())
            // The unsent decline is delivered first, then the same bytes go up again and get a fresh proposal.
            server.enqueue(json("""{"decision":"decline","receipt":{"written":0,"fact_ids":[]}}"""))
            val newRef = "labprop_654321"
            server.enqueue(json("""{"doc_id":"doc_2","proposal_id":"$newRef","card_id":"$cardId","elapsed_ms":7}"""))
            server.enqueue(json("""{"card_id":"$cardId","type":"confirm.labs","data":{"proposal_id":"$newRef","writable_count":1,
                "items":[{"name":"PSA","value":"0.03","unit":"ng/mL","date":"2026-11-19","writable":true,"reason":null}],
                "source":{"file_name":"report.jpg","pages":1}}}"""))
            val again = api.read(server.uploadUrl()) as LabDocuments.Proposal.Pending
            assertEquals(newRef, again.ref)
            assertTrue(again.summary.canApprove)
            assertEquals(LabDocuments.RESENT_AFTER_DECLINE, again.summary.lines.first())
            assertTrue(journal["patient"].orEmpty().isEmpty())
            repeat(2) { assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            val delivered = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("""{"kind":"labs","ref":"$ref","decision":"decline"}""", delivered.body.readUtf8())
            // A second decline of the new proposal is recorded on its own and does not touch the old one.
            api.recordDecline("patient", again.digest, again.ref)
            assertEquals(newRef, journal["patient"]?.get("digest")?.ref)
        }
    }

    @Test fun aDeclineThatCouldNotBeDeliveredDoesNotBlockSendingThePhotoAgain() = runBlocking {
        localServer().use { server ->
            server.queueLab()
            val api = server.api()
            api.declineOnce(server, coordinator())
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(json("""{"doc_id":"doc_1","proposal_id":"$ref","card_id":"$cardId","elapsed_ms":7}"""))
            server.enqueue(json("""{"card_id":"$cardId","type":"confirm.labs","data":{"proposal_id":"$ref","writable_count":1,
                "items":[{"name":"PSA","value":"0.03","unit":"ng/mL","date":"2026-11-19","writable":true,"reason":null}],
                "source":{"file_name":"report.jpg","pages":1}}}"""))
            val again = api.read(server.uploadUrl()) as LabDocuments.Proposal.Pending
            assertEquals(ref, again.ref)
            assertTrue(again.summary.canApprove)
            // The old decision is forgotten so a later sync cannot reject the reopened proposal.
            val before = server.requestCount
            api.syncDeclines("patient") { true }
            assertEquals(before, server.requestCount)
        }
    }

    @Test fun comparatorRowsShowTheSourceTextAndSkippedRowsGiveAPlainReason() = runBlocking {
        localServer().use { server ->
            server.enqueue(json("""{"doc_id":"doc_1","proposal_id":"$ref","card_id":"$cardId"}"""))
            server.enqueue(json("""{"card_id":"$cardId","type":"confirm.labs","data":{"proposal_id":"$ref","writable_count":1,
                "items":[{"name":"超敏PSA","value":"<0.01","qualifier":"<","unit":"ng/mL","date":"2026-11-19","writable":true,"reason":null},
                {"name":"游离PSA","value":"0.012","unit":"ng/mL","writable":false,"reason":"unknown_point"},
                {"name":"总PSA","value":"0.08","writable":false,"reason":"unit_missing"}],
                "source":{"file_name":"report.jpg","pages":1}}}"""))
            val summary = (server.api().read(server.uploadUrl()) as LabDocuments.Proposal.Pending).summary
            assertTrue(summary.canApprove)
            assertTrue(summary.lines.contains("超敏PSA：<0.01 ng/mL\n日期：2026-11-19\n会记下（单子上写的是 <0.01）"))
            assertTrue(summary.lines.contains("游离PSA：0.012 ng/mL\n这项先不记：${LabDocuments.UNMAPPED_REASON}"))
            assertTrue(summary.lines.contains("总PSA：0.08\n这项先不记：单子上没写单位"))
        }
    }

    @Test fun readOnlyCardRejectsApprovalAndDismissDoesNotRecordAChoice() = runBlocking {
        localServer().use { server ->
            server.queueLab(writableCount = 0)
            val proposal = server.api().read(server.uploadUrl()) as LabDocuments.Proposal.Pending
            assertFalse(proposal.summary.canApprove)
            assertTrue(proposal.summary.lines.any { "这项先不记：看不出抽血日期" in it })
            val coordinator = coordinator()
            val foreground = Any()
            coordinator.foreground(foreground, true)
            val result = async {
                coordinator.labs(proposal.summary, persistDecline = { error("Unexpected decline") }) {
                    error("Unexpected approval")
                }
            }
            val card = withTimeout(2000) { coordinator.pending.filterNotNull().first() }
            assertFalse(coordinator.decide(foreground, card.challenge, ConfirmChoice.Approve))
            assertTrue(coordinator.decide(foreground, card.challenge, ConfirmChoice.Dismiss))
            assertEquals(LabOutcome.Dismissed, result.await())
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun expiryOfTheCardDoesNotRecordOrSubmitADecision() = runBlocking {
        localServer().use { server ->
            server.queueLab()
            val proposal = server.api().read(server.uploadUrl()) as LabDocuments.Proposal.Pending
            val coordinator = coordinator(timeoutMs = 20)
            coordinator.foreground(Any(), true)
            assertEquals(LabOutcome.TimedOut, coordinator.labs(proposal.summary,
                persistDecline = { error("Unexpected decline") }) { error("Unexpected approval") })
            assertNull(coordinator.pending.value)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun completedUploadShowsOriginalReceiptWithoutGettingACardOrPostingADecision() = runBlocking {
        localServer().use { server ->
            server.enqueue(json("""{"proposal_id":"$ref","status":"confirm","receipt":{"written_items":2,"derived_facts":3}}"""))
            assertEquals(LabDocuments.Proposal.Finished(ref, "记下了 2 项化验结果"),
                server.api().read(server.uploadUrl()))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun receiptWithContractWrittenCountUsesTheConfirmedLabCount() = runBlocking {
        localServer().use { server ->
            server.queueLab()
            server.enqueue(json("""{"receipt":{"written":1,"fact_ids":["some-fact"]}}"""))
            val api = server.api()
            val proposal = api.read(server.uploadUrl()) as LabDocuments.Proposal.Pending
            assertEquals("记下了 1 项化验结果", api.commit(proposal) { true }.display())
        }
    }

    @Test fun showsEachReadOnlyRowAndBothUnmatchedLists() = runBlocking {
        localServer().use { server ->
            val rows = (1..9).joinToString(",") { n ->
                """{"name":"项目$n","value":$n,"writable":false,"reason":"unknown_point"}"""
            }
            server.enqueue(json("""{"proposal_id":"$ref","card_id":"$cardId",
                "unmatched":[{"name":"上传回报里的项目","reason":"missing_date"}]}"""))
            server.enqueue(json("""{"card_id":"$cardId","type":"confirm.labs","data":{"proposal_id":"$ref","writable_count":0,
                "items":[$rows,{"name":"没有数值的项目","writable":false,"reason":"unsupported_value"}],
                "unmatched":[{"name":"卡片里的项目","reason":"unit_mismatch"}],"source":{"file_name":"report.jpg"}}}"""))
            val summary = (server.api().read(server.uploadUrl()) as LabDocuments.Proposal.Pending).summary
            assertFalse(summary.canApprove)
            for (n in 1..9) assertTrue(summary.lines.contains("项目$n：$n\n这项先不记：${LabDocuments.UNMAPPED_REASON}"))
            assertTrue(summary.lines.contains("没有数值的项目：没认出数值\n这项先不记：数值的写法认不出"))
            assertTrue(summary.lines.contains("上传回报里的项目\n这项先不记：看不出抽血日期"))
            assertTrue(summary.lines.contains("卡片里的项目\n这项先不记：单位对不上"))
        }
    }

    @Test fun disablingDuringRecognitionInvalidatesItEvenIfReenabledBeforeTheResponse() = runBlocking {
        localServer().use { server ->
            val layer = com.superline.app.bootstrap.MedicalLayerState(true, true) { true }
            server.enqueue(json(server.bootstrap()))
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            layer.provision(client.bootstrap())
            assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            val session = checkNotNull(layer.session())
            server.enqueue(json("""{"proposal_id":"$ref","card_id":"$cardId"}""").setBodyDelay(300, TimeUnit.MILLISECONDS))
            val result = async(kotlinx.coroutines.Dispatchers.IO) {
                server.api().read(server.uploadUrl()) { layer.isCurrent(session) }
            }
            assertEquals("/app/v1/uploads", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            layer.setEnabled(false)
            layer.setEnabled(true)
            assertNull(result.await())
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun uploadFailureNeverOpensACardOrPostsAConfirmation() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503))
            val result = runCatching { server.api().read(server.uploadUrl()) }
            assertEquals(503, (result.exceptionOrNull() as SuperlineHttpError).status)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun aCardForADifferentProposalCannotBeConfirmed() = runBlocking {
        localServer().use { server ->
            server.enqueue(json("""{"proposal_id":"$ref","card_id":"$cardId"}"""))
            server.enqueue(json("""{"card_id":"$cardId","type":"confirm.labs","data":{"proposal_id":"other"}}"""))
            val result = runCatching { server.api().read(server.uploadUrl()) }
            assertTrue(result.isFailure)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun anUntrustedUploadUrlOrRedirectNeverReceivesTheDeviceToken() = runBlocking {
        localServer().use { server ->
            localServer().use { other ->
                val api = server.api()
                assertTrue(runCatching { api.read(other.uploadUrl()) }.isFailure)
                assertEquals(0, server.requestCount)
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.uploadUrl()))
                assertTrue(runCatching { api.read(server.uploadUrl()) }.isFailure)
                assertEquals(1, server.requestCount)
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test fun anUploadThatTimesOutWhileTheServerKeepsWorkingIsSentOnceMoreAndReusesTheProposal() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
            server.queueLab()
            val api = LabDocuments(
                SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }, uploadTimeoutSeconds = 1),
                LabDeclines({ journal[it].orEmpty() }, { owner, records -> journal[owner] = records }),
            )
            val proposal = api.read(server.uploadUrl())
            assertTrue(proposal is LabDocuments.Proposal.Pending)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun aRejectedUploadIsNotRetried() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(422))
            val api = server.api()
            try { api.read(server.uploadUrl()); fail("expected a rejection") } catch (_: SuperlineHttpError) {}
            assertEquals(1, server.requestCount)
        }
    }
}
