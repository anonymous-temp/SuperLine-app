package com.superline.app.personal

import com.superline.core.mcp.ConfirmFeedback
import com.superline.core.mcp.ConfirmRun
import com.superline.core.mcp.withManagedInvocation
import com.superline.core.mcp.wireString
import com.wangzan101.mika.core.action.Origin
import com.superline.core.personal.PersonalToolRegistry
import com.superline.core.personal.ReadToolTurn
import com.superline.core.personal.unavailableRead
import com.wangzan101.mika.core.cap.mcp.McpEndpoint
import com.wangzan101.mika.core.cap.mcp.McpToolDescriptor
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import java.io.Closeable
import java.util.UUID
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
    private val medicalSession: () -> Long? = { 0L },
    private val memoryEnabled: () -> Boolean,
) : PersonalToolRegistry {
    private data class Session(
        val config: McpServerConfig,
        val generation: Long,
        val endpoint: McpEndpoint,
        var users: Int = 0,
    )
    private val mutex = Mutex()
    private var session: Session? = null
    private var retryAt = 0L
    private val localNames = PersonalAgent.TOOLS.map { it.name }.toSet()

    init {
        scope.launch {
            try {
                servers.servers.collect {
                    mutex.withLock { if (session?.config != current()) close() }
                }
            } finally {
                withContext(NonCancellable) { mutex.withLock { close() } }
            }
        }
    }

    override suspend fun snapshot(): ReadToolTurn = withContext(Dispatchers.IO) {
        // One confirmation run per model turn: a refusal in this turn is not asked again in it.
        val run = ConfirmRun("personal-" + UUID.randomUUID(), PERSONAL_CONVERSATION)
        mutex.withLock {
            val generation = medicalSession()
            val config = current()
            val endpoint = config?.let { acquire(it, generation) }
            val descriptors = endpoint?.tools().orEmpty()
            val memory = memoryEnabled()
            PersonalToolRegistry.snapshot(endpoint?.serverId.orEmpty(), descriptors, localNames,
                config?.allowedTools?.toSet(), memory) { server, name, args ->
                withContext(Dispatchers.IO) dispatch@{
                    if (config == null) return@dispatch unavailableRead()
                    val expected = descriptors.single { it.name == name }
                    call(config, generation, server, expected, args, run)
                }
            }
        }
    }

    /** Internal memory calls share the retained session without entering the model catalogue. */
    suspend fun internalCall(name: String, args: JsonObject): McpResult {
        require(name in setOf("mem_open", "mem_recall", "mem_remember", "mem_forget", "mem_update", "trial_match_result"))
        val generation = medicalSession()
        val config = current() ?: return unavailableRead()
        val tool = mutex.withLock { acquire(config, generation)?.tools()?.singleOrNull { it.name == name } }
            ?: return unavailableRead()
        return call(config, generation, config.id, tool, args, null)
    }

    private suspend fun call(
        config: McpServerConfig, generation: Long?, server: String, expected: McpToolDescriptor, args: JsonObject,
        run: ConfirmRun?,
    ): McpResult {
        val result = invoke(config, generation, server, expected, args, run)
        val retryable = expected.annotations.readOnlyHint == true || !args.wireString("request_id").isNullOrBlank()
        return if (result.transportFailure && retryable && !PersonalToolRegistry.confirmed(expected.name)) {
            invoke(config, generation, server, expected, args, run)
        } else result
    }

    private suspend fun invoke(
        config: McpServerConfig, generation: Long?, server: String, expected: McpToolDescriptor, args: JsonObject,
        run: ConfirmRun?,
    ): McpResult {
        val name = expected.name
        val active = mutex.withLock {
            if (current() != config || name.startsWith("mem_") && !memoryEnabled()) return@withLock null
            val endpoint = acquire(config, generation) ?: return@withLock null
            if (endpoint.serverId != server || endpoint.tools().singleOrNull { it.name == name } != expected) return@withLock null
            session?.also { it.users++ }
        } ?: return unavailableRead()
        var broken = false
        try {
            val result = if (PersonalToolRegistry.confirmed(name)) {
                withTimeoutOrNull(CONFIRM_MS) {
                    withManagedInvocation(run, Origin.Model(0)) { active.endpoint.call(name, args) }
                } ?: McpResult(ConfirmFeedback.Unverified, isError = true)
            } else {
                withTimeoutOrNull(TOOL_MS) { active.endpoint.call(name, args) }
                    ?: unavailableRead().copy(transportFailure = true)
            }
            broken = result.transportFailure
            return if (generation == medicalSession()) result else unavailableRead()
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    active.users--
                    if (broken && session === active) session = null
                    if (session !== active && active.users == 0) (active.endpoint as? Closeable)?.close()
                }
            }
        }
    }

    suspend fun releaseWhenDisabled() = mutex.withLock {
        if (current() == null) close()
        retryAt = 0L
    }

    private fun current(): McpServerConfig? = servers.managedReadConfig(managedUrl(), token)

    private suspend fun acquire(config: McpServerConfig, generation: Long?): McpEndpoint? {
        if (generation == null || generation != medicalSession()) return null
        session?.takeIf { it.config == config && it.generation == generation }?.let { return it.endpoint }
        close()
        if (monotonicMs() < retryAt || current() != config) return null
        // Opening a session includes several HTTPS requests and their handshakes.
        val endpoint = withTimeoutOrNull(6_000) { servers.openManagedRead(config, token, internalMemory = true) }
        if (endpoint == null || current() != config || generation != medicalSession()) {
            (endpoint as? Closeable)?.close()
            retryAt = monotonicMs() + 3000
            return null
        }
        session = Session(config, generation, endpoint)
        return endpoint
    }

    private fun close() {
        session?.takeIf { it.users == 0 }?.let { (it.endpoint as? Closeable)?.close() }
        session = null
    }

    private fun monotonicMs() = System.nanoTime() / 1_000_000

    private companion object {
        const val PERSONAL_CONVERSATION = "personal-main"
        // On the lab, sched_constraints waits on the server's memory service and took 12-40 s.
        const val TOOL_MS = 30_000L
        // The coordinator waits 120 s for his decision plus summary, grant, submission and recovery calls.
        const val CONFIRM_MS = 195_000L
    }
}
