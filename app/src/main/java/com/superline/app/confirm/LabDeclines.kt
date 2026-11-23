package com.superline.app.confirm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
internal data class LabDecline(val ref: String, val synced: Boolean = false)

/** Retain each decline until the server acknowledges it; it never blocks recognising the same bytes again. */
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

    /**
     * Forget the retained decision for these bytes so the same photo is recognised afresh: a decline only ever
     * covers the one proposal it was given for. A decision the server has not seen yet is delivered first on a
     * best-effort basis. Returns true when a decision had been recorded.
     */
    suspend fun release(owner: String, digest: String, submit: suspend (String) -> Unit): Boolean = syncLock.withLock {
        val entry = synchronized(this) { load(owner)[digest] } ?: return@withLock false
        if (!entry.synced) {
            try {
                submit(entry.ref)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline: the old proposal simply stays open on the server and the new upload reuses it.
            }
        }
        synchronized(this) { save(owner, load(owner) - digest) }
        true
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
