package com.superline.app.personal

import com.superline.core.mcp.ConfirmFeedback
import com.superline.core.personal.PersonalToolRegistry
import com.superline.core.personal.ReadToolTurn
import com.superline.core.personal.unavailableRead
import com.wangzan101.mika.core.cap.mcp.McpEndpoint
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/** Process-owned managed connection. Never consults user-added MCP servers. */
internal class ManagedReadTools(
    private val scope: CoroutineScope,
    private val servers: McpServerStore,
    private val managedUrl: () -> String?,
    private val token: String,
    private val memoryEnabled: () -> Boolean,
) : PersonalToolRegistry {
    private data class Session(val config: McpServerConfig, val endpoint: McpEndpoint, val createdAt: Long)
    private val mutex = Mutex()
    private var session: Session? = null
    private var expiry: Job? = null
    private var retryAt = 0L
    private val localNames = PersonalAgent.TOOLS.map { it.name }.toSet()

    init {
        scope.launch {
            servers.servers.collect {
                mutex.withLock {
                    if (session?.config != current()) close()
                }
            }
        }
    }

    override suspend fun snapshot(): ReadToolTurn = withContext(Dispatchers.IO) {
        // One confirmation run per model turn: a refusal in this turn is not asked again in it.
        val run = com.superline.core.mcp.ConfirmRun("personal-" + java.util.UUID.randomUUID(), PERSONAL_CONVERSATION)
        mutex.withLock {
            val config = current()
            val endpoint = config?.let { acquire(it) }
            val descriptors = endpoint?.tools().orEmpty()
            val memory = memoryEnabled()
            PersonalToolRegistry.snapshot(endpoint?.serverId.orEmpty(), descriptors, localNames,
                config?.allowedTools?.toSet(), memory) { server, name, args ->
                withContext(Dispatchers.IO) {
                    mutex.withLock dispatch@{
                        if (config == null || current() != config || (name.startsWith("mem_") && !memoryEnabled())) {
                            return@dispatch unavailableRead()
                        }
                        val expected = descriptors.single { it.name == name }
                        fun matches(connection: McpEndpoint?) = connection != null && connection.serverId == server &&
                            connection.tools().singleOrNull { it.name == name } == expected && current() == config &&
                            (!name.startsWith("mem_") || memoryEnabled())
                        val active = acquire(config)
                        if (!matches(active) || active == null) return@dispatch unavailableRead()
                        // The native card waits for his tap; the gate never retries a submission.
                        if (PersonalToolRegistry.confirmed(name)) return@dispatch withTimeoutOrNull(CONFIRM_MS) {
                            com.superline.core.mcp.withManagedInvocation(run, com.wangzan101.mika.core.action.Origin.Model(0)) {
                                active.call(name, args)
                            }
                        } ?: McpResult(ConfirmFeedback.Unverified, isError = true)
                        val result = read(active, name, args)
                        if (!result.transportFailure) return@dispatch result
                        close()
                        val fresh = acquire(config)
                        if (!matches(fresh) || fresh == null) return@dispatch unavailableRead()
                        read(fresh, name, args).also {
                            if (it.transportFailure) {
                                close()
                                retryAt = monotonicMs() + 3000
                            }
                        }
                    }
                }
            }
        }
    }

    private fun current(): McpServerConfig? = servers.managedReadConfig(managedUrl(), token)

    private suspend fun acquire(config: McpServerConfig): McpEndpoint? {
        session?.takeIf { it.config == config && monotonicMs() - it.createdAt < 120_000 }?.let {
            keepAlive()
            return it.endpoint
        }
        close()
        if (monotonicMs() < retryAt || current() != config) return null
        // Opening a session includes several HTTPS requests and their handshakes.
        val endpoint = withTimeoutOrNull(6_000) { servers.openManagedRead(config, token) }
        if (endpoint == null || current() != config) {
            (endpoint as? Closeable)?.close()
            retryAt = monotonicMs() + 3000
            return null
        }
        session = Session(config, endpoint, monotonicMs())
        keepAlive()
        return endpoint
    }

    private fun keepAlive() {
        expiry?.cancel()
        expiry = scope.launch {
            delay(45_000)
            mutex.withLock {
                expiry = null
                close()
            }
        }
    }

    // A write retried after a transport failure carries the same request ID, so the server replays it.
    private suspend fun read(endpoint: McpEndpoint, name: String, args: JsonObject): McpResult =
        withTimeoutOrNull(if (PersonalToolRegistry.writes(name)) WRITE_MS else READ_MS) { endpoint.call(name, args) }
            ?: unavailableRead().copy(transportFailure = true)

    private fun close() {
        expiry?.cancel()
        expiry = null
        (session?.endpoint as? Closeable)?.close()
        session = null
    }

    private fun monotonicMs() = System.nanoTime() / 1_000_000

    private companion object {
        const val PERSONAL_CONVERSATION = "personal-main"
        // On the lab, sched_constraints waits on the server's memory service and took 12-40 s.
        const val READ_MS = 30_000L
        const val WRITE_MS = 30_000L
        // The coordinator waits 120 s for his decision plus summary, grant, submission and recovery calls.
        const val CONFIRM_MS = 195_000L
    }
}
