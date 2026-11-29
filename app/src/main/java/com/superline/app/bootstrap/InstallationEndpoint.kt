package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.CancellationException

/** Only a complete, authenticated bootstrap can select a different origin. */
internal class InstallationEndpoint(
    private val client: SuperlineClient,
    private val builtInBase: String,
    private val save: (String) -> Unit,
) {
    data class Result(val config: BootstrapConfig, val base: String)

    private var started = false

    suspend fun bootstrap(expectedPatient: String?): Result {
        val base = client.apiBase
        val builtIn = if (started || base == builtInBase) null else runCatching { client.atBase(builtInBase) }.getOrNull()
        val current = try {
            Result(client.bootstrap(), base)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (builtIn == null || base == builtIn.apiBase) throw e
            Result(builtIn.bootstrap(), builtIn.apiBase)
        }
        val advertised = current.config.apiBase ?: return current
        if (expectedPatient != null && current.config.patient.id != expectedPatient) return current
        val candidate = try {
            client.atBase(advertised)
        } catch (_: IllegalArgumentException) {
            return current
        }
        if (candidate.apiBase == current.base ||
            (current.base.startsWith("https://") && !candidate.apiBase.startsWith("https://"))) return current
        return try {
            val config = candidate.bootstrap()
            if (config.patient.id == current.config.patient.id) Result(config, candidate.apiBase) else current
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            current
        }
    }

    fun activate(result: Result) {
        if (client.apiBase != result.base) {
            save(result.base)
            client.useBase(result.base)
        }
        started = true
    }
}
