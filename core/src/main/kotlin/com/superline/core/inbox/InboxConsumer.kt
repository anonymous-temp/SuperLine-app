package com.superline.core.inbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** One loop per process. All durable mutations go through the personal conversation store. */
class InboxConsumer(
    private val cursor: () -> InboxJournal,
    private val fetch: suspend (Long) -> InboxPage,
    private val accept: suspend (InboxMessage) -> Unit,
    private val ack: suspend (Long) -> Unit,
    private val acked: suspend (Long) -> Unit,
    private val unauthorized: (Exception) -> Boolean = { false },
    private val onFailure: () -> Unit = {},
    private val beforePoll: suspend () -> Unit = {},
    private val afterDelivery: suspend () -> Unit = {},
) {
    private val reconnect = Channel<Unit>(Channel.CONFLATED)

    fun expedite() { reconnect.trySend(Unit) }

    suspend fun poll() {
        beforePoll()
        for (id in cursor().pendingAcks) {
            try {
                ack(id)
                acked(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (unauthorized(e)) throw e
                onFailure()
            }
        }
        val after = cursor().cursor
        for (row in fetch(after).messages) {
            if (row.id <= after) continue
            accept(row.decode())
            afterDelivery()
        }
    }

    suspend fun run() {
        var failures = 0
        while (true) {
            try {
                poll()
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure()
                if (unauthorized(e)) {
                    // The current credential has no authority. Wait for a new foreground attempt.
                    reconnect.receive()
                } else {
                    val delay = (1000L shl failures).coerceAtMost(30_000) + Random.nextLong(500)
                    failures = (failures + 1).coerceAtMost(5)
                    withTimeoutOrNull(delay) { reconnect.receive() }
                }
            }
        }
    }
}
