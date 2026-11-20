package com.superline.app.bootstrap

import com.superline.app.PersonalRuntimeSlot
import com.superline.app.composer.AttachmentTarget
import com.superline.app.composer.attachmentTarget
import com.superline.app.confirm.*
import com.superline.app.inbox.inboxDeliveryActive
import com.superline.app.net.SuperlineClient
import com.superline.app.pages.PatientPage
import com.superline.app.pages.medicalTitle
import com.superline.app.personal.ManagedReadTools
import com.superline.core.inbox.InboxConsumer
import com.superline.core.inbox.InboxJournal
import com.superline.core.personal.PatientSnapshot
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MedicalLayerSwitchTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun enableDisableEnableCancelsLiveMedicalChatAndRestoresItsConversation() = runBlocking {
        withTimeout(20_000) {
            localServer().use { server ->
                val origin = server.loopbackUrl("/").toString()
                val snapshotUrl = server.loopbackUrl("/app/v1/snapshot").toString()
                val uploadUrl = server.loopbackUrl("/app/v1/uploads").toString()
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
                        return when (request.path) {
                            "/app/v1/bootstrap" -> MockResponse().setBody(server.bootstrap())
                            "/app/v1/snapshot" -> MockResponse().setBody("""{"text":"已配置的患者快照"}""")
                            "/mcp" -> {
                                val rpc = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                                val result = when (rpc["method"]?.jsonPrimitive?.content) {
                                    "initialize" -> """{"protocolVersion":"2025-03-26"}"""
                                    "notifications/initialized" -> return MockResponse().setResponseCode(202)
                                    "tools/list" -> """{"tools":[{"name":"health_overview","inputSchema":{"type":"object"},
                                        "annotations":{"readOnlyHint":true}}]}"""
                                    else -> error("Unexpected MCP call")
                                }
                                MockResponse().setBody("""{"jsonrpc":"2.0","id":${rpc["id"]},"result":$result}""")
                            }
                            else -> error("Unexpected API route")
                        }
                    }
                }
                val client = SuperlineClient(origin, { FAKE_TOKEN })
                val config = client.bootstrap().copy(
                    medicalLayer = MedicalLayerConfig(persona = "已配置的医学人设", snapshotUrl = snapshotUrl,
                        pages = listOf(ManagedPage("memory", "我的病程记忆"))),
                    documents = ManagedDocuments(uploadUrl),
                )
                val layer = MedicalLayerState(managed = true, localEnabled = true) { true }
                layer.provision(config)
                val enabled = { layer.enabled.value }
                val store = McpServerStore(tmp.root, AesGcmKeyCipher { SecretKeySpec(ByteArray(32), "AES") },
                    managedUrl = { config.mcp.url }, managedLayerEnabled = enabled)
                store.add(McpServerConfig(id = ManagedSettings.MCP_ID, name = "Super-Line", url = config.mcp.url,
                    allowLocalHttp = true, trust = "trust-annotations"), FAKE_TOKEN).getOrThrow()

                val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
                val tools = ManagedReadTools(scope, store, { config.mcp.url }, FAKE_TOKEN) { true }
                val snapshot = PatientSnapshot {
                    ManagedConfig.medical(layer.config, enabled())?.snapshotUrl?.let { client.snapshotText(it) }.orEmpty()
                }
                val medicalStore = Store()
                val nativeStore = Store()
                val turns = Channel<ModelTurn>(Channel.UNLIMITED)
                val stopped = CompletableDeferred<Unit>()
                val model = object : ChatModel {
                    override val capabilities = Capabilities(true, false, 128_000, false)
                    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                        turns.send(ModelTurn(system, messages.toList(), tools.map { it.name }))
                        if (messages.last().parts.any { it is Part.Text && "等待中的问题" in it.text } && !stopped.isCompleted) {
                            try {
                                awaitCancellation()
                            } finally {
                                stopped.complete(Unit)
                            }
                        }
                        return ModelReply(listOf(Part.Text("已收到")), StopReason.EndTurn, null)
                    }
                }
                val runtimes = PersonalRuntimeSlot(enabled) { medical ->
                    val chatScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
                    val prompt = managedPrompt(config, enabled, { null }, snapshot).takeIf { medical }
                    Runtime(PersonalAgent(if (medical) medicalStore else nativeStore, chatScope, { model }, Actions,
                        promptContext = prompt, toolRegistry = tools.takeIf { medical }), chatScope)
                }

                val polling = Channel<Boolean>(Channel.UNLIMITED)
                scope.launch {
                    inboxDeliveryActive(MutableStateFlow(true), MutableStateFlow(false), layer.enabled).collectLatest { active ->
                        if (!active) return@collectLatest
                        InboxConsumer(cursor = { InboxJournal() }, fetch = {
                            try {
                                polling.send(true)
                                awaitCancellation()
                            } finally {
                                polling.trySend(false)
                            }
                        }, accept = { error("No fetched message") }, ack = {}, acked = {}).run()
                    }
                }

                var commits = 0
                val coordinator = ConfirmCoordinator({ error("Only lab cards are expected") }, { _, _ -> null },
                    NoJournal, enabled = enabled)
                val owner = Any()
                val summary = ConfirmSummary("确认化验结果", listOf("化验"), "写入")
                coordinator.foreground(owner, true)

                fun assertSurfaces(active: Boolean) {
                    assertEquals(active, ManagedConfig.quickActions(layer.config, enabled()).isNotEmpty())
                    assertEquals(if (active) "我的病程记忆" else null,
                        PatientPage.Memory.medicalTitle(enabled(), config.medicalLayer?.pages))
                    assertEquals(if (active) AttachmentTarget.Upload(uploadUrl) else AttachmentTarget.Native,
                        attachmentTarget(enabled(), ManagedConfig.documents(layer.config, enabled())))
                }

                fun assertModel(turn: ModelTurn, medical: Boolean) {
                    assertEquals(medical, "已配置的医学人设" in turn.system)
                    assertEquals(medical, "已配置的患者快照" in turn.system)
                    assertEquals(medical, "health_overview" in turn.tools)
                }

                try {
                    assertSurfaces(true)
                    assertTrue(polling.receive())
                    val firstRuntime = runtimes.current()
                    firstRuntime.agent.send("等待中的问题")
                    assertModel(turns.receive(), medical = true)

                    val pending = scope.async { coordinator.labs(summary) { LabReceipt(++commits, 0, commits) } }
                    val oldCard = coordinator.pending.filterNotNull().first()
                    layer.setEnabled(false)
                    runtimes.retireInactive()
                    coordinator.cancelPending()
                    snapshot.invalidate()
                    stopped.await()
                    pending.join()
                    assertTrue(pending.isCancelled)
                    assertNull(coordinator.pending.value)
                    assertFalse(coordinator.decide(owner, oldCard.challenge, ConfirmChoice.Approve))
                    assertEquals(0, commits)
                    assertFalse(polling.receive())
                    assertSurfaces(false)

                    val requests = server.requestCount
                    assertTrue(store.connections().connections.isEmpty())
                    assertTrue(tools.snapshot().specs.isEmpty())
                    assertEquals(LabOutcome.Unavailable, coordinator.labs(summary) { LabReceipt(++commits, 0, commits) })
                    val nativeRuntime = runtimes.current()
                    nativeRuntime.agent.send("普通聊天")
                    val native = turns.receive()
                    assertModel(native, medical = false)
                    assertFalse(native.messages.any { Part.Text("等待中的问题") in it.parts })
                    nativeStore.state.first { state -> state.messages.any { it.role == "assistant" } }
                    assertEquals(requests, server.requestCount)
                    medicalStore.state.first { state -> state.messages.any { it.role == "user" && it.handled } }
                    assertFalse(medicalStore.state.value.messages.any { it.text == "已收到" })

                    layer.setEnabled(true)
                    runtimes.retireInactive()
                    assertSurfaces(true)
                    assertTrue(polling.receive())
                    val restoredRuntime = runtimes.current()
                    assertNotSame(firstRuntime, restoredRuntime)
                    // The existing transcript is available to the next turn without replaying the interrupted request.
                    assertTrue(turns.tryReceive().isFailure)
                    restoredRuntime.agent.send("继续刚才的对话")
                    val restored = turns.receive()
                    assertModel(restored, medical = true)
                    assertTrue(restored.messages.any { Part.Text("等待中的问题") in it.parts })
                    assertFalse(restored.messages.any { Part.Text("普通聊天") in it.parts })
                    medicalStore.state.first { state -> state.messages.any { it.role == "assistant" && it.text == "已收到" } }

                    val next = scope.async { coordinator.labs(summary) { LabReceipt(++commits, 0, commits) } }
                    val newCard = coordinator.pending.filterNotNull().first()
                    assertFalse(coordinator.decide(owner, oldCard.challenge, ConfirmChoice.Approve))
                    assertTrue(coordinator.decide(owner, newCard.challenge, ConfirmChoice.Approve))
                    assertEquals(LabOutcome.Written(LabReceipt(1, 0, 1)), next.await())
                    assertEquals(1, commits)
                } finally {
                    scope.cancel()
                }
            }
        }
    }

    private data class ModelTurn(val system: String, val messages: List<Message>, val tools: List<String>)

    private class Runtime(val agent: PersonalAgent, private val scope: CoroutineScope) : AutoCloseable {
        override fun close() = scope.cancel()
    }

    private class Store : PersonalStore {
        override val state = MutableStateFlow(PersonalState())
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }

    private object Actions : PersonalActions {
        override fun start(conversationId: String, goal: String) = error("No task expected")
        override fun revise(conversationId: String, instruction: String) = error("No revision expected")
        override fun cancel(conversationId: String) = error("No cancellation expected")
        override fun remember(text: String, quote: String) = error("No memory write expected")
        override fun memory() = ""
    }

    private object NoJournal : ConfirmJournal {
        override fun requestId(key: String): String? = error("No MCP confirmation expected")
        override fun save(key: String, requestId: String) = error("No MCP confirmation expected")
        override fun complete(key: String) = error("No MCP confirmation expected")
        override fun declined(key: String): Boolean = error("No MCP confirmation expected")
        override fun decline(key: String) = error("No MCP confirmation expected")
    }
}
