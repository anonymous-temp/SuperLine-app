package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class BootstrapFailure { Connection, Unauthorized, PatientChanged }

sealed interface BootstrapState {
    object Connecting : BootstrapState
    data class Failed(val reason: BootstrapFailure) : BootstrapState
    data class Ready(val config: BootstrapConfig) : BootstrapState
}

interface BootstrapSettings {
    fun load(): BootstrapRecord?
    fun matches(config: BootstrapConfig): Boolean
    fun install(config: BootstrapConfig, previous: BootstrapConfig?)
    fun save(record: BootstrapRecord)
    fun shouldRefresh(record: BootstrapRecord): Boolean = false
}

class BootstrapCoordinator(
    private val client: SuperlineClient,
    private val settings: BootstrapSettings,
    private val scope: String,
    private val onReady: (BootstrapConfig) -> Unit = {},
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<BootstrapState>(BootstrapState.Connecting)
    val state = mutableState.asStateFlow()

    suspend fun ensureReady(): BootstrapState {
        val observed = mutableState.value
        return mutex.withLock {
            val current = mutableState.value
            if (current is BootstrapState.Ready || current !== observed && current is BootstrapState.Failed) {
                return@withLock current
            }
            mutableState.value = BootstrapState.Connecting
            val result = withContext(Dispatchers.IO) {
                try {
                    loadOrInstall()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SuperlineHttpError) {
                    BootstrapState.Failed(if (e.status == 401 || e.status == 403) BootstrapFailure.Unauthorized else BootstrapFailure.Connection)
                } catch (_: Exception) {
                    BootstrapState.Failed(BootstrapFailure.Connection)
                }
            }
            if (result is BootstrapState.Ready) onReady(result.config)
            mutableState.value = result
            result
        }
    }

    private suspend fun loadOrInstall(): BootstrapState {
        val saved = settings.load()
        val scoped = saved?.takeIf { it.scope == scope && it.version in 1..RECORD_VERSION && it.complete &&
            it.config.model.main == "deepseek-flash" }
        val ready = scoped?.takeIf { settings.matches(it.config) }
        if (ready != null && !settings.shouldRefresh(ready)) return BootstrapState.Ready(ready.config)
        val config = try {
            client.bootstrap()
        } catch (e: IOException) {
            if (e is SuperlineHttpError && e.status in setOf(401, 403)) throw e
            if (ready != null) return BootstrapState.Ready(ready.config)
            // A scoped legacy installation may need its MCP settings updated to match the saved v2 switch.
            scoped?.takeIf { it.version < RECORD_VERSION }?.config ?: throw e
        }
        // Keep existing local data inaccessible if authorization is reassigned.
        if (saved != null && saved.config.patient.id != config.patient.id) {
            return BootstrapState.Failed(BootstrapFailure.PatientChanged)
        }
        if (ready?.config == config && ready.version == RECORD_VERSION) return BootstrapState.Ready(config)
        val pending = BootstrapRecord(scope, config, complete = false, version = RECORD_VERSION)
        val needsInstall = ready == null || !settings.matches(config)
        settings.save(pending)
        if (needsInstall) settings.install(config, saved?.config)
        check(settings.matches(config))
        settings.save(pending.copy(complete = true))
        return BootstrapState.Ready(config)
    }

    private companion object {
        const val RECORD_VERSION = 2
    }
}
