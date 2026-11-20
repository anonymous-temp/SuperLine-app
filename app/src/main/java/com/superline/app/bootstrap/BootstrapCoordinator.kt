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
import kotlinx.serialization.json.JsonObject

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
    fun saveWithVoice(record: BootstrapRecord, voice: JsonObject?) = save(record)
    fun hasVoiceConfig(scope: String): Boolean = true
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
        val ready = saved?.takeIf { it.scope == scope && it.version == 1 && it.complete && settings.matches(it.config) }
        if (ready != null && ready.config.medicalLayer != null && settings.hasVoiceConfig(scope)) return BootstrapState.Ready(ready.config)
        var voice: JsonObject? = null
        val config = try {
            client.bootstrap { voice = it }
        } catch (e: IOException) {
            // A legacy cache without voice can still open the app offline.
            if (ready != null && (e !is SuperlineHttpError || e.status != 401 && e.status != 403)) {
                return BootstrapState.Ready(ready.config)
            }
            throw e
        }
        // Keep existing local data inaccessible if authorization is reassigned.
        if (saved != null && saved.config.patient.id != config.patient.id) {
            return BootstrapState.Failed(BootstrapFailure.PatientChanged)
        }
        val pending = BootstrapRecord(scope, config, complete = false)
        settings.saveWithVoice(pending, voice)
        settings.install(config, saved?.config)
        check(settings.matches(config))
        settings.saveWithVoice(pending.copy(complete = true), voice)
        return BootstrapState.Ready(config)
    }
}
