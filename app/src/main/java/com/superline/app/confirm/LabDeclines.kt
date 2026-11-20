package com.superline.app.confirm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
internal data class LabDecline(val ref: String, val synced: Boolean = false)

/** Retain the decision for the exact uploaded bytes and retry the original reference until acknowledged. */
internal class LabDeclines(
    private val load: (String) -> Map<String, LabDecline>,
    private val save: (String, Map<String, LabDecline>) -> Unit,
    private val wake: () -> Unit = {},
) {
    private val syncLock = Mutex()

    @Synchronized fun find(owner: String, digest: String): LabDecline? = load(owner)[digest]

    @Synchronized fun record(owner: String, digest: String, ref: String) {
        val entries = load(owner)
        if (digest in entries) return
        save(owner, entries + (digest to LabDecline(ref)))
        wake()
    }

    suspend fun flush(owner: String, active: () -> Boolean, submit: suspend (String) -> Unit) = syncLock.withLock {
        val pending = synchronized(this) { load(owner).filterValues { !it.synced } }
        for ((digest, decision) in pending) {
            if (!active()) break
            try {
                submit(decision.ref)
                synchronized(this) {
                    val entries = load(owner)
                    if (entries[digest] == decision) save(owner, entries + (digest to decision.copy(synced = true)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The server may have processed the decision even if its response was lost.
            }
        }
    }
}
