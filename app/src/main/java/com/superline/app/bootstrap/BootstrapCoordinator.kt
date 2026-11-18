package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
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
}

class BootstrapCoordinator(
    private val client: SuperlineClient,
    private val settings: BootstrapSettings,
    private val scope: String,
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
            mutableState.value = result
            result
        }
    }

    private suspend fun loadOrInstall(): BootstrapState {
        val saved = settings.load()
        if (saved != null && saved.scope == scope && saved.version == 1 && saved.complete && settings.matches(saved.config)) {
            return BootstrapState.Ready(saved.config)
        }
        val config = client.bootstrap()
        // Keep existing local data inaccessible if authorization is reassigned.
        if (saved != null && saved.config.patient.id != config.patient.id) {
            return BootstrapState.Failed(BootstrapFailure.PatientChanged)
        }
        val pending = BootstrapRecord(scope, config, complete = false)
        settings.save(pending)
        settings.install(config, saved?.config)
        check(settings.matches(config))
        settings.save(pending.copy(complete = true))
        return BootstrapState.Ready(config)
    }
}
