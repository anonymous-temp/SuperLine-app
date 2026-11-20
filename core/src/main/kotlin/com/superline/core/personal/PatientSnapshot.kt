package com.superline.core.personal

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** One cache per provisioned patient. Never reuse an expired or invalidated result on failure. */
class PatientSnapshot(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val fetch: suspend () -> String,
) {
    private val mutex = Mutex()
    private val generation = AtomicLong()
    private var fetchedGeneration = -1L
    private var text: String? = null
    private var savedAt = 0L

    suspend fun get(): String? = mutex.withLock {
        val current = generation.get()
        text?.takeIf { fetchedGeneration == current && now() - savedAt <= 60_000 }?.let { return it }
        text = try {
            withTimeoutOrNull(850) { fetch().trim().take(600).takeIf(String::isNotBlank) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        fetchedGeneration = current
        savedAt = now()
        text.takeIf { generation.get() == current }
    }

    fun invalidate() { generation.incrementAndGet() }
}
