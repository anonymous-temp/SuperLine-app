package com.superline.app.confirm

import com.superline.app.cards.CardLoad
import com.superline.app.cards.CardRepository
import com.superline.core.mcp.*
import com.superline.core.personal.PatientSnapshot
import com.superline.core.personal.PersonalPromptContext
import com.superline.app.net.SuperlineClient
import com.superline.app.personal.ManagedReadTools
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import javax.crypto.spec.SecretKeySpec
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.personal.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ConfirmCoordinatorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val run = ConfirmRun("run", "conversation")
    private val op = ConfirmOperation(ConfirmKind.Trial, "SLT-0007", "request-1234")
    private val summary = ConfirmSummary("试验", listOf("逐条核对"), "同意核对")
    private val owner = Any()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun labsWaitNineMinutesWhileOtherCardsWaitTwo() = kotlinx.coroutines.test.runTest {
        val coordinator = ConfirmCoordinator({ summary }, { _, _ -> null }, InMemoryConfirmJournal())
        coordinator.foreground(owner, true)
        val lab = async { coordinator.labs(summary) { error("No approval") } }
        testScheduler.advanceTimeBy(120_001)
        assertFalse(lab.isCompleted)
        testScheduler.advanceTimeBy(419_998)
        assertFalse(lab.isCompleted)
        testScheduler.advanceTimeBy(2)
        assertTrue(lab.isCompleted)
        assertEquals(LabOutcome.TimedOut, lab.await())

        val trial = async { coordinator.await(run, op) }
        testScheduler.advanceTimeBy(119_999)
        assertFalse(trial.isCompleted)
        testScheduler.advanceTimeBy(2)
        assertTrue(trial.isCompleted)
        assertNull(coordinator.pending.value)
    }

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

    @Test fun aSubmissionWaitsForTheScreenToComeBackAndThenShowsTheCard() = runBlocking {
        val decisions = mutableListOf<Boolean>()
        val log = mutableListOf<String>()
        val coordinator = coordinator(decisions, screenWait = 5_000, log = { log += it })
        // A phone task has just opened something over the app: none of its screens is in front when the submission arrives.
        val waiting = async { coordinator.await(run, op) }
        delay(200)
        assertNull(coordinator.pending.value)
        assertFalse(waiting.isCompleted)
        coordinator.foreground(owner, true)
        val card = withTimeout(2_000) { coordinator.pending.filterNotNull().first() }
        assertTrue(coordinator.decide(owner, card.challenge, ConfirmChoice.Approve))
        assertTrue(waiting.await() is ConfirmGrant.Approved)
        assertEquals(listOf(true), decisions)
        assertEquals(listOf("confirm trial showing_card", "confirm trial answer_approve"), log)
    }

    @Test fun aRequestThatEndsWithoutADecisionSaysWhy() = runBlocking {
        val log = mutableListOf<String>()
        val absent = coordinator(mutableListOf(), screenWait = 100, log = { log += it })
        assertEquals(ConfirmFeedback.NoCard, (absent.await(run, op) as ConfirmGrant.Blocked).feedback)
        assertEquals(listOf("confirm trial refused_no_screen"), log)
        // A summary the app cannot read is refused with its own reason; no card is shown for it.
        val unreadable = ConfirmCoordinator({ error("bad summary") }, { _, _ -> null }, InMemoryConfirmJournal(), log = { log += it })
        unreadable.foreground(owner, true)
        assertEquals(ConfirmFeedback.Unverified, (unreadable.await(run, op) as ConfirmGrant.Blocked).feedback)
        assertEquals("confirm trial refused_failed_IllegalStateException", log.last())
        assertNull(unreadable.pending.value)
        // The words logged are outcomes only: no reference, title or line of a card.
        assertTrue(log.none { op.ref in it || summary.title in it })
    }

    @Test fun dismissingTheCardSettlesTheRunWithoutReportingADecision() = runBlocking {
        val decisions = mutableListOf<Boolean>()
        val coordinator = coordinator(decisions)
        coordinator.foreground(owner, true)
        val awaiting = async { coordinator.await(run, op) }
        val card = coordinator.pending.filterNotNull().first()
        assertTrue(coordinator.decide(owner, card.challenge, ConfirmChoice.Dismiss))
        val feedback = com.superline.core.mcp.ConfirmFeedback.Dismissed
        assertEquals(feedback, (awaiting.await() as ConfirmGrant.Blocked).feedback)
        assertEquals(feedback, (coordinator.await(run, op) as ConfirmGrant.Blocked).feedback)
        assertNull(coordinator.pending.value)
        assertTrue(decisions.isEmpty())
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

    @Test fun disabledLayerCannotOpenOrApproveAConfirmation() = runBlocking {
        val coordinator = ConfirmCoordinator(
            { error("Disabled confirmation fetched a summary") },
            { _, _ -> error("Disabled confirmation submitted a decision") },
            InMemoryConfirmJournal(),
            enabled = { false },
        )
        coordinator.foreground(owner, true)
        assertTrue(coordinator.await(run, op) is ConfirmGrant.Blocked)
        assertFalse(coordinator.decide(owner, "disabled", ConfirmChoice.Approve))
        assertNull(coordinator.pending.value)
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
        assertTrue((coordinator.await(run, op) as ConfirmGrant.Blocked).feedback.contains("暂时无法核实提交结果"))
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

    @Test fun approvedBookingContinuesWithPairedAndRedactedModelHistory() =
        bookingProposalContinues(ConfirmChoice.Approve)

    @Test fun declinedBookingContinuesWithPairedAndRedactedModelHistory() =
        bookingProposalContinues(ConfirmChoice.Decline)

    private fun bookingProposalContinues(choice: ConfirmChoice) = runBlocking {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val ref = "prop_0123456789ab"
            val token = "cfm_" + "B".repeat(32)
            val cardId = "card_0123456789ab"
            val items = """[{"service":"lab","label":"抽血","date":"2026-12-07","time":"08:00","place":"临江医院","prep":"空腹"},
                {"service":"inject","label":"打针","date":"2026-12-07","time":"09:30","place":"临江医院","prep":"带就诊卡"}]"""
            val proposal = """{"proposal_id":"$ref","status":"held","expires_at":"2026-11-18T09:30:00+08:00",
                "server_time":"2026-11-18T09:00:00+08:00","total_on_site_min_est":42,"what_happens":"请按时到院",
                "items":$items}"""
            fun rpc(id: Int, result: String) = MockResponse().setBody("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
            server.enqueue(rpc(1, """{"protocolVersion":"2025-03-26"}"""))
            server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(rpc(2, """{"tools":[
                {"name":"booking_propose","inputSchema":{"type":"object","properties":{"items":{"type":"array"}}},"annotations":{"readOnlyHint":false}},
                {"name":"booking_submit","inputSchema":{"type":"object","properties":{"proposal_id":{"type":"string"},
                    "confirm_token":{"type":"string"},"request_id":{"type":"string"}},"required":["proposal_id","request_id"]},
                    "annotations":{"x-superline-confirm":true}}
            ]}"""))
            val client = SuperlineClient(server.url("/").toString(), { "fake-device" })
            val api = ConfirmApi(client)
            val journal = InMemoryConfirmJournal()
            val coordinator = ConfirmCoordinator(api::summary, api::decide, journal)
            coordinator.foreground(owner, true)
            val url = server.url("/mcp").toString()
            val store = McpServerStore(tmp.newFolder(), AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") },
                managedUrl = { url }, managedConfirm = coordinator::await)
            store.add(McpServerConfig(id = "superline", name = "SuperLine", url = url, allowLocalHttp = true,
                trust = "trust-annotations"), "fake-device").getOrThrow()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val registry = ManagedReadTools(scope, store, { url }, "fake-device") { true }
                registry.snapshot()
                fun stream(delta: String, reason: String): MockResponse {
                    val event = """{"choices":[{"delta":$delta,"finish_reason":"$reason"}]}"""
                    return MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("data: $event\n\ndata: [DONE]\n\n")
                }
                val proposalDelta = """{"reasoning_content":"先生成预约方案。","tool_calls":[{"index":0,"id":"propose",
                    "function":{"name":"booking_propose","arguments":"{\"items\":[{\"service\":\"lab\",\"date\":\"2026-11-19\",\"time\":\"08:00\"}],\"confirm_token\":\"forged-value\"}"}}]}"""
                server.enqueue(stream(Json.parseToJsonElement(proposalDelta).toString(), "tool_calls"))
                server.enqueue(rpc(3, """{"structuredContent":{"ok":true,"cards":["$cardId"],"data":{"proposal_id":"$ref"}}}"""))
                server.enqueue(MockResponse().setBody(proposal))
                val conversation = object : PersonalStore {
                    override val state = MutableStateFlow(PersonalState(greetingShown = true))
                    override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
                }
                val actions = object : PersonalActions {
                    override fun start(conversationId: String, goal: String) = error("Unexpected task")
                    override fun revise(conversationId: String, instruction: String) = error("Unexpected task")
                    override fun cancel(conversationId: String) = error("Unexpected task")
                    override fun remember(text: String, quote: String) = error("Unexpected memory write")
                    override fun memory() = ""
                }
                var snapshots = 0
                val context = PersonalPromptContext("人设", "", PatientSnapshot { "快照${++snapshots}" }, { true }) { null }
                val fetched = mutableListOf<String>()
                val agent = PersonalAgent(conversation, scope, { client.model("deepseek-flash") }, actions,
                    promptContext = context, toolRegistry = registry, onCard = { fetched += it })
                agent.send("帮我约抽血")
                val card = withTimeout(5000) { coordinator.pending.filterNotNull().first() }
                assertEquals("看一下这次预约", card.summary.title)
                assertEquals("等你确认…", agent.preview.value)
                assertEquals(listOf(cardId), agent.pendingCards.value)
                assertEquals(listOf(cardId), fetched)
                val cards = CardRepository("patient", scope, {
                    Json.parseToJsonElement("""{"card_id":"$cardId","title":"预约方案","type":"confirm.booking",
                        "created_at":"2026-11-18T09:00:00+08:00","data":$proposal}""").jsonObject
                }, coordinator)
                val inlineRef = checkNotNull((cards.get(cardId) as CardLoad.Available).card.bookingProposalId)
                assertEquals(ref, inlineRef)
                assertEquals(BookingStatus.Pending, cards.bookingStates?.value?.get(inlineRef))
                assertEquals(6, server.requestCount)
                val approved = choice == ConfirmChoice.Approve
                if (approved) server.enqueue(MockResponse().setBody(proposal))
                server.enqueue(MockResponse().setBody(if (approved) """{"confirm_token":"$token"}""" else "{}"))
                if (approved) server.enqueue(rpc(4, """{"structuredContent":{"ok":true,"data":{"booking_ids":["booking-1","booking-2"],"confirm_token":"$token"}}}"""))
                val answer = "请查看预约卡。"
                server.enqueue(stream("""{"content":"${answer}superline-card task_invalid"}""", "stop"))
                assertTrue(coordinator.decide(owner, card.challenge, choice))
                val response = withTimeout(5000) { conversation.state.first { it.messages.any { m -> m.role == "assistant" } } }
                assertEquals(answer, response.messages.last().text)
                assertEquals(listOf(cardId), response.messages.last().cardIds)
                val repeat = registry.snapshot().call(Part.ToolCall("retry", "booking_submit", """{"proposal_id":"$ref"}"""))
                assertEquals(!approved, repeat.isError)
                assertNull(coordinator.pending.value)
                cards.refreshBookingStatus(ref)
                assertEquals(if (approved) BookingStatus.Submitted else BookingStatus.Cancelled, cards.bookingStates?.value?.get(inlineRef))
                conversation.state.value = decodePersonalState(Json, Json.encodeToString(PersonalState.serializer(), response))
                server.enqueue(stream("""{"content":"收到。"}""", "stop"))
                agent.send("12月7日这两项还需要我确认吗？")
                withTimeout(5000) { conversation.state.first { it.messages.last().text == "收到。" } }
                val requests = List(server.requestCount) { checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
                assertEquals(if (approved) 11 else 9, requests.size)
                assertEquals("/app/v1/proposals/$ref", requests[5].path)
                val modelRequests = requests.filter { it.path == "/v1/chat/completions" }
                assertEquals(3, modelRequests.size)
                val body = modelRequests[1].body.readUtf8()
                val messages = Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray.map { it.jsonObject }
                assertEquals(listOf("system", "user", "assistant", "tool", "assistant", "tool"), messages.map { it.wireString("role") })
                assertTrue(messages.first().wireString("content")!!.contains("快照2"))
                assertEquals("先生成预约方案。", messages[2].wireString("reasoning_content"))
                assertEquals("", messages[4].wireString("reasoning_content"))
                val names = listOf("booking_propose", "booking_submit")
                messages.drop(2).chunked(2).forEachIndexed { index, (assistant, result) ->
                    val call = assistant.getValue("tool_calls").jsonArray.single().jsonObject
                    assertEquals(call.wireString("id"), result.wireString("tool_call_id"))
                    assertEquals("function", call.wireString("type"))
                    val function = call.getValue("function").jsonObject
                    assertEquals(names[index], function.wireString("name"))
                    assertTrue(function.getValue("arguments").jsonPrimitive.isString)
                    val args = Json.parseToJsonElement(function.getValue("arguments").jsonPrimitive.content).jsonObject
                    if (index == 1) assertEquals(mapOf("proposal_id" to JsonPrimitive(ref)), args)
                }
                val receipt = messages.last().wireString("content")!!
                val envelope = Json.parseToJsonElement(receipt).jsonObject
                val outcome = envelope.getValue("data").jsonObject
                assertEquals(if (approved) "submitted" else "cancelled", outcome.wireString("status"))
                assertEquals(ref, outcome.wireString("proposal_id"))
                if (approved) {
                    assertTrue(envelope.wireString("say")!!.contains(com.superline.core.mcp.ConfirmFeedback.Confirmed))
                    assertEquals(listOf("booking-1", "booking-2"), outcome.getValue("booking_ids").jsonArray.map { it.jsonPrimitive.content })
                    assertEquals(listOf("2026-12-07 08:00", "2026-12-07 09:30"), outcome.getValue("items").jsonArray.map {
                        val item = it.jsonObject
                        "${item.wireString("date")} ${item.wireString("time")}"
                    })
                } else assertEquals(
                    com.superline.core.mcp.ConfirmFeedback.declined(com.superline.core.mcp.ConfirmKind.Proposal),
                    envelope.getValue("error").jsonObject.wireString("message"),
                )
                val followupBody = modelRequests.last().body.readUtf8()
                val followupMessages = Json.parseToJsonElement(followupBody).jsonObject.getValue("messages").jsonArray.map { it.jsonObject }
                // The next turn replays the turn's calls in order, each paired with its result, before the reply.
                assertEquals(listOf("system", "user", "assistant", "tool", "assistant", "tool", "assistant", "user"),
                    followupMessages.map { it.wireString("role") })
                val proposed = followupMessages[2].getValue("tool_calls").jsonArray.single().jsonObject
                assertEquals("booking_propose", proposed.getValue("function").jsonObject.wireString("name"))
                assertEquals(proposed.wireString("id"), followupMessages[3].wireString("tool_call_id"))
                assertTrue(ref in followupMessages[3].wireString("content")!!)
                val replay = followupMessages[4].getValue("tool_calls").jsonArray.single().jsonObject
                assertEquals("booking_submit", replay.getValue("function").jsonObject.wireString("name"))
                assertEquals(replay.wireString("id"), followupMessages[5].wireString("tool_call_id"))
                assertEquals(receipt, followupMessages[5].wireString("content"))
                assertEquals(answer, followupMessages[6].wireString("content"))
                assertFalse(token in body || "confirm_token" in body || "forged-value" in body)
                assertFalse(token in followupBody || "confirm_token" in followupBody)
                val post = requests.single { it.path == "/app/v1/confirm" }
                val decision = if (approved) "confirm" else "decline"
                assertEquals("""{"kind":"proposal","ref":"$ref","decision":"$decision"}""", post.body.readUtf8())
                val submissions = requests.filter { it.path == "/mcp" }.mapNotNull {
                    val params = Json.parseToJsonElement(it.body.readUtf8()).jsonObject["params"] as? JsonObject
                    params?.takeIf { p -> p.wireString("name") == "booking_submit" }
                }
                assertEquals(if (approved) 1 else 0, submissions.size)
                if (approved) {
                    val params = submissions.single()
                    assertEquals("booking_submit", params.wireString("name"))
                    val args = params.getValue("arguments").jsonObject
                    assertEquals(token, args.wireString("confirm_token"))
                    assertEquals(ref, args.wireString("proposal_id"))
                    assertEquals("confirm-$ref", args.wireString("request_id"))
                }
                val restarted = ConfirmCoordinator(api::summary, api::decide, journal)
                restarted.foreground(owner, true)
                if (approved) server.enqueue(MockResponse().setBody(
                    """{"proposal_id":"$ref","status":"submitted","booking_ids":["booking-1","booking-2"],"items":$items}""",
                ))
                val operation = ConfirmOperation(ConfirmKind.Proposal, ref, "confirm-$ref")
                val recovered = restarted.await(ConfirmRun("after-restart", "personal-main"), operation)
                if (approved) {
                    val recoveredData = parseObject((recovered as ConfirmGrant.Submitted).result.text)!!.getValue("data").jsonObject
                    assertEquals("submitted", recoveredData.wireString("status"))
                    assertEquals("09:30", recoveredData.getValue("items").jsonArray.last().jsonObject.wireString("time"))
                    assertEquals("/app/v1/proposals/$ref", server.takeRequest().path)
                } else assertEquals(ConfirmGrant.Declined, recovered)
                assertNull(restarted.pending.value)
                assertEquals(if (approved) BookingStatus.Submitted else BookingStatus.Cancelled, restarted.bookingStates.value[ref])
                assertEquals(requests.size + if (approved) 1 else 0, server.requestCount)
                assertEquals("先生成预约方案。", messages[2].wireString("reasoning_content"))
                assertEquals("The app-authored tool call has no model reasoning", "", messages[4].wireString("reasoning_content"))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun personalReadThenAttendedSubmissionWaitsForCardAndKeepsTokenOnWire() = runBlocking {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val token = "cfm_" + "B".repeat(32)
            fun rpc(id: Int, result: String) = MockResponse().setBody("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
            fun enqueueCatalogue() {
                server.enqueue(rpc(1, """{"protocolVersion":"2025-03-26"}"""))
                server.enqueue(MockResponse().setResponseCode(202))
                server.enqueue(rpc(2, """{"tools":[
                {"name":"status_read","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}},
                {"name":"today","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true,"x-superline-confirm":false}},
                {"name":"trial_match_start","inputSchema":{"type":"object"},"annotations":{"x-superline-confirm":true}}
                ]}"""))
            }
            val api = ConfirmApi(com.superline.app.net.SuperlineClient(server.url("/").toString(), { "fake-device" }))
            val coordinator = ConfirmCoordinator(api::summary, api::decide, InMemoryConfirmJournal())
            coordinator.foreground(owner, true)
            val url = server.url("/mcp").toString()
            val store = McpServerStore(tmp.root, AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") },
                managedUrl = { url }, managedConfirm = coordinator::await)
            store.add(McpServerConfig(id = "superline", name = "SuperLine", url = url, allowLocalHttp = true,
                trust = "trust-annotations"), "fake-device").getOrThrow()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            enqueueCatalogue()
            val task = store.connections()
            try {
                val endpoint = task.connections.single().endpoint
                enqueueCatalogue()
                val reads = ManagedReadTools(scope, store, { url }, "fake-device") { true }.snapshot()
                // The personal turn offers the submission only behind the native card.
                assertEquals(listOf("status_read", "trial_match_start"), reads.specs.map { it.name })
                assertEquals(setOf("trial_match_start"), reads.writes)
                val refArgs = """{"trial_id":"SLT-0007"}"""
                server.enqueue(rpc(3, """{"structuredContent":{"ok":true,"today":"2026-11-18","server_time":"2026-11-18T08:00:00+08:00","data":{"status":"ready"}}}"""))
                assertFalse(reads.call(Part.ToolCall("read", "status_read", "{}")).isError)
                val summaryBody = """{"trial_id":"SLT-0007","title":"试验核对","what_happens":"核对资料","duration_min_est":15}"""
                server.enqueue(MockResponse().setBody(summaryBody))
                val submission = async {
                    withConfirmRun(run) {
                        withManagedAction(Origin.Model(1), autonomous = false) {
                            endpoint.call("trial_match_start", Json.parseToJsonElement(refArgs).jsonObject)
                        }
                    }
                }
                val card = withTimeout(5000) { coordinator.pending.filterNotNull().first() }
                assertEquals("试验核对", card.summary.title)
                assertTrue("能不能参加，最后由医生定。" in card.summary.lines)
                assertEquals(8, server.requestCount)
                server.enqueue(MockResponse().setBody(summaryBody))
                server.enqueue(MockResponse().setBody("""{"confirm_token":"$token"}"""))
                server.enqueue(rpc(3, """{"structuredContent":{"ok":true,"data":{"receipt":"$token"}}}"""))
                assertTrue(coordinator.decide(owner, card.challenge, ConfirmChoice.Approve))
                val result = submission.await()
                assertFalse(result.isError)
                assertFalse(token in result.text)
                val requests = List(server.requestCount) { server.takeRequest() }
                assertEquals(11, requests.size)
                val read = Json.parseToJsonElement(requests[6].body.clone().readUtf8()).jsonObject
                assertEquals("status_read", read.getValue("params").jsonObject.wireString("name"))
                assertEquals("/app/v1/consents/SLT-0007", requests[7].path)
                assertEquals(requests[7].path, requests[8].path)
                assertEquals("/app/v1/confirm", requests[9].path)
                assertEquals("/mcp", requests.last().path)
                assertTrue(requests.dropLast(1).none { token in it.body.clone().readUtf8() })
                val final = Json.parseToJsonElement(requests.last().body.readUtf8()).jsonObject.getValue("params").jsonObject
                assertEquals("trial_match_start", final.wireString("name"))
                assertEquals(token, final.getValue("arguments").jsonObject.wireString("confirm_token"))
            } finally {
                task.close()
                scope.cancel()
            }
        }
    }

    @Test fun personalTurnSubmissionWaitsForCardAndKeepsTokenOnWire() = runBlocking {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val token = "cfm_" + "B".repeat(32)
            fun rpc(id: Int, result: String) = MockResponse().setBody("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
            fun enqueueCatalogue() {
                server.enqueue(rpc(1, """{"protocolVersion":"2025-03-26"}"""))
                server.enqueue(MockResponse().setResponseCode(202))
                server.enqueue(rpc(2, """{"tools":[
                {"name":"status_read","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}},
                {"name":"today","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true,"x-superline-confirm":false}},
                {"name":"trial_match_start","inputSchema":{"type":"object","properties":{"trial_id":{"type":"string"}}},"annotations":{"x-superline-confirm":true}}
                ]}"""))
            }
            val api = ConfirmApi(com.superline.app.net.SuperlineClient(server.url("/").toString(), { "fake-device" }))
            val coordinator = ConfirmCoordinator(api::summary, api::decide, InMemoryConfirmJournal())
            coordinator.foreground(owner, true)
            val url = server.url("/mcp").toString()
            val store = McpServerStore(tmp.root, AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") },
                managedUrl = { url }, managedConfirm = coordinator::await)
            store.add(McpServerConfig(id = "superline", name = "SuperLine", url = url, allowLocalHttp = true,
                trust = "trust-annotations"), "fake-device").getOrThrow()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            enqueueCatalogue()
            val task = store.connections()
            try {
                task.connections.single().endpoint
                enqueueCatalogue()
                val reads = ManagedReadTools(scope, store, { url }, "fake-device") { true }.snapshot()
                // The personal turn offers the submission only behind the native card.
                assertEquals(listOf("status_read", "trial_match_start"), reads.specs.map { it.name })
                assertEquals(setOf("trial_match_start"), reads.writes)
                val refArgs = """{"trial_id":"SLT-0007"}"""
                server.enqueue(rpc(3, """{"structuredContent":{"ok":true,"today":"2026-11-18","server_time":"2026-11-18T08:00:00+08:00","data":{"status":"ready"}}}"""))
                assertFalse(reads.call(Part.ToolCall("read", "status_read", "{}")).isError)
                val summaryBody = """{"trial_id":"SLT-0007","title":"试验核对","what_happens":"核对资料","duration_min_est":15}"""
                server.enqueue(MockResponse().setBody(summaryBody))
                // The chat itself asks: no task run, the adapter supplies the confirmation context.
                val submission = async { reads.call(Part.ToolCall("write", "trial_match_start", refArgs)) }
                val card = withTimeout(5000) { coordinator.pending.filterNotNull().first() }
                assertEquals("试验核对", card.summary.title)
                assertTrue("能不能参加，最后由医生定。" in card.summary.lines)
                assertEquals(8, server.requestCount)
                server.enqueue(MockResponse().setBody(summaryBody))
                server.enqueue(MockResponse().setBody("""{"confirm_token":"$token"}"""))
                // Same session as the status_read call, so the next JSON-RPC ID is 4.
                server.enqueue(rpc(4, """{"structuredContent":{"ok":true,"data":{"receipt":"$token"}}}"""))
                assertTrue(coordinator.decide(owner, card.challenge, ConfirmChoice.Approve))
                val result = submission.await()
                assertFalse(result.isError)
                assertFalse(token in result.text)
                val requests = List(server.requestCount) { server.takeRequest() }
                assertEquals(11, requests.size)
                val read = Json.parseToJsonElement(requests[6].body.clone().readUtf8()).jsonObject
                assertEquals("status_read", read.getValue("params").jsonObject.wireString("name"))
                assertEquals("/app/v1/consents/SLT-0007", requests[7].path)
                assertEquals(requests[7].path, requests[8].path)
                assertEquals("/app/v1/confirm", requests[9].path)
                assertEquals("/mcp", requests.last().path)
                assertTrue(requests.dropLast(1).none { token in it.body.clone().readUtf8() })
                val final = Json.parseToJsonElement(requests.last().body.readUtf8()).jsonObject.getValue("params").jsonObject
                assertEquals("trial_match_start", final.wireString("name"))
                assertEquals(token, final.getValue("arguments").jsonObject.wireString("confirm_token"))
            } finally {
                task.close()
                scope.cancel()
            }
        }
    }

    private fun coordinator(
        decisions: MutableList<Boolean>,
        timeout: Long = 5000,
        journal: ConfirmJournal = InMemoryConfirmJournal(),
        screenWait: Long = 0,
        log: (String) -> Unit = {},
        load: () -> ConfirmSummary = { summary },
    ) = ConfirmCoordinator({ load() }, { _, approved ->
        decisions += approved
        "cfm_" + "Q".repeat(32)
    }, journal, timeout, screenWaitMs = screenWait, log = log)
}

private class InMemoryConfirmJournal : ConfirmJournal {
    private val attempts = mutableMapOf<String, String>()
    private val refusals = mutableSetOf<String>()
    override fun requestId(key: String) = attempts[key]
    override fun save(key: String, requestId: String) { attempts[key] = requestId }
    override fun complete(key: String) { attempts.remove(key) }
    override fun declined(key: String) = key in refusals
    override fun decline(key: String) { attempts.remove(key); refusals.add(key) }
}
