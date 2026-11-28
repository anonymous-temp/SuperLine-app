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
    data class Ready(val config: BootstrapConfig, val offline: Boolean = false, val showOfflineNotice: Boolean = false) : BootstrapState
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
    private val onUnavailable: () -> Unit = {},
    private val onCheckFailure: (String) -> Unit = {},
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    internal var installationEndpoint: InstallationEndpoint? = null
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<BootstrapState>(BootstrapState.Connecting)
    val state = mutableState.asStateFlow()

    private var checkedAt: Long? = null

    private var verifiedAt: Long? = null

    suspend fun ensureReady(): BootstrapState = update(null)

    internal suspend fun beforeSend() = update(SEND_WINDOW_MS, sending = true)
    private fun periodicInterval() = (mutableState.value as? BootstrapState.Ready)?.let {
        if (it.offline && !it.showOfflineNotice) FAILURE_RETRY_MS else RESIDENT_INTERVAL_MS
    } ?: RESIDENT_INTERVAL_MS
    internal suspend fun periodicCheck() = revalidate(mutex.withLock { periodicInterval() })
    internal suspend fun untilPeriodicCheck(): Long = mutex.withLock {
        val interval = periodicInterval()
        checkedAt?.let { (interval - (nowMs() - it)).coerceIn(0L, interval) } ?: 0L
    }

    internal suspend fun revalidate(maxAgeMs: Long): BootstrapState = update(maxAgeMs)

    private suspend fun update(maxAgeMs: Long?, sending: Boolean = false): BootstrapState {
        val observed = mutableState.value
        return mutex.withLock {
            val current = mutableState.value
            if (maxAgeMs == null && current is BootstrapState.Ready) return@withLock current
            if (sending) {
                val now = nowMs()
                if (current is BootstrapState.Ready && !current.offline &&
                    verifiedAt?.let { now - it <= SEND_WINDOW_MS } == true) return@withLock current
                if ((current is BootstrapState.Failed || current is BootstrapState.Ready && current.offline) &&
                    checkedAt?.let { now - it < FAILURE_RETRY_MS } == true) return@withLock current
            } else if (maxAgeMs != null && checkedAt?.let { nowMs() - it < maxAgeMs } == true) return@withLock current
            if (current !== observed && current is BootstrapState.Failed) return@withLock current
            if (current !is BootstrapState.Ready) mutableState.value = BootstrapState.Connecting
            var fetched = false
            val result = withContext(Dispatchers.IO) {
                try {
                    loadOrInstall(refresh = maxAgeMs != null) { fetched = true }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SuperlineHttpError) {
                    BootstrapState.Failed(if (e.status == 401 || e.status == 403) BootstrapFailure.Unauthorized else BootstrapFailure.Connection)
                } catch (e: Exception) {
                    onCheckFailure(e.javaClass.simpleName)
                    BootstrapState.Failed(BootstrapFailure.Connection)
                }
            }
            if (result is BootstrapState.Ready) onReady(result.config) else onUnavailable()
            checkedAt = nowMs()
            if (fetched && result is BootstrapState.Ready && !result.offline) verifiedAt = checkedAt
            val published = if (result is BootstrapState.Ready && result.offline)
                result.copy(showOfflineNotice = current is BootstrapState.Ready && current.offline)
            else result
            mutableState.value = published
            published
        }
    }

    private suspend fun loadOrInstall(refresh: Boolean, onFetched: () -> Unit): BootstrapState {
        val saved = settings.load()
        val scoped = saved?.takeIf { it.scope == scope && it.version in 1..RECORD_VERSION && it.complete &&
            it.config.model.main in it.config.model.options }
        val ready = scoped?.takeIf { settings.matches(it.config) }
        if (ready != null && !refresh && !settings.shouldRefresh(ready)) return BootstrapState.Ready(ready.config)
        var offline = false
        var route: InstallationEndpoint.Result? = null
        val config = try {
            route = installationEndpoint?.bootstrap(saved?.config?.patient?.id)
            (route?.config ?: client.bootstrap()).also { onFetched() }
        } catch (e: IOException) {
            // Never log the message, body, URL or credentials.
            onCheckFailure(if (e is SuperlineHttpError) "HTTP_${e.status}" else e.javaClass.simpleName)
            if (e is SuperlineHttpError && e.status in setOf(401, 403)) {
                scoped?.let { settings.save(it.copy(complete = false, version = RECORD_VERSION)) }
                throw e
            }
            if (ready != null) return BootstrapState.Ready(ready.config, offline = true)
            offline = true
            // A scoped legacy installation may need its MCP settings updated to match the saved v2 switch.
            scoped?.takeIf { it.version < RECORD_VERSION }?.config ?: throw e
        }
        // Keep existing local data inaccessible if authorization is reassigned.
        if (saved != null && saved.config.patient.id != config.patient.id) {
            settings.save(saved.copy(complete = false, version = RECORD_VERSION))
            return BootstrapState.Failed(BootstrapFailure.PatientChanged)
        }
        // The clock advances on every fetch. Persist only changes in provisioned settings.
        if (ready != null && ready.config.copy(clock = config.clock, apiBase = config.apiBase) == config && ready.version == RECORD_VERSION) {
            route?.let { installationEndpoint?.activate(it) }
            return BootstrapState.Ready(ready.config)
        }
        val pending = BootstrapRecord(scope, config, complete = false, version = RECORD_VERSION)
        val needsInstall = ready == null || !settings.matches(config)
        settings.save(pending)
        if (needsInstall) settings.install(config, saved?.config)
        check(settings.matches(config))
        route?.let { installationEndpoint?.activate(it) }
        settings.save(pending.copy(complete = true))
        return BootstrapState.Ready(config, offline)
    }

    private companion object {
        const val RECORD_VERSION = 2
        const val RESIDENT_INTERVAL_MS = 600_000L
        const val SEND_WINDOW_MS = 60_000L
        const val FAILURE_RETRY_MS = 5_000L
    }
}
