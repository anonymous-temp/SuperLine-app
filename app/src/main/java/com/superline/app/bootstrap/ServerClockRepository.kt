package com.superline.app.bootstrap

import android.os.SystemClock
import com.superline.core.personal.PersonalServerTime
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The server's date and time, the one source every prompt reads. A reading is the server's time together with the
 * monotonic clock ([elapsedMs], `SystemClock.elapsedRealtime`, which counts deep sleep and ignores changes to the
 * phone's own clock) at the moment it arrived; "now" is that reading moved on by the monotonic time since. So a prompt
 * costs no request: the network is asked when there is no reading yet, or when the newest reading or attempt is
 * [refreshMs] old. A failed refresh keeps the last reading. Readings seen in other replies of the server ([observe]:
 * the bootstrap, the model proxy's `X-Superline-Time`) count as fresh ones.
 */
class ServerClockRepository(
    private val fetch: suspend () -> ServerDate,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val refreshMs: Long = REFRESH_MS,
) {
    private class Reading(val server: Instant, val atElapsed: Long)

    private val gate = Mutex()
    @Volatile private var reading: Reading? = null
    @Volatile private var attemptedAt: Long? = null
    @Volatile private var attempts = 0

    suspend fun promptTime(): String? = serverTime()?.prompt

    suspend fun serverTime(): PersonalServerTime? {
        val asked = attempts
        // Callers that queued behind a refresh take its outcome, even a failed one, instead of asking again.
        if (due()) gate.withLock { if (attempts == asked && due()) refresh() }
        return reading?.let(::now)
    }

    /** A server date read from another reply; [atElapsed] is when that reply arrived. */
    fun observe(date: ServerDate, atElapsed: Long = elapsedMs()) {
        // ServerDate checked the time against its date and zone when it was built.
        accept(Reading(OffsetDateTime.parse(date.serverTime).toInstant(), atElapsed))
    }

    private fun due(): Boolean {
        val last = reading ?: return true
        val newest = maxOf(last.atElapsed, attemptedAt ?: last.atElapsed)
        return elapsedMs() - newest >= refreshMs
    }

    private suspend fun refresh() {
        attempts++
        attemptedAt = elapsedMs()
        val date = try {
            fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        observe(date)
    }

    @Synchronized private fun accept(next: Reading) {
        val current = reading
        if (current == null || next.atElapsed >= current.atElapsed) reading = next
    }

    private fun now(at: Reading): PersonalServerTime {
        val local = at.server.plusMillis(elapsedMs() - at.atElapsed).atZone(SHANGHAI).toOffsetDateTime()
            .truncatedTo(ChronoUnit.SECONDS)
        val today = local.toLocalDate()
        // Minutes, not seconds: the line sits in the chat's system prompt, and a time that changes between the steps
        // of one turn makes the provider re-read everything after it instead of serving it from its prefix cache.
        val minute = local.truncatedTo(ChronoUnit.MINUTES)
        return PersonalServerTime(today, "本轮服务端日期（今天）：$today，当前服务端时间：$minute（上海时间）。", local)
    }

    companion object {
        /** How old the newest reading may be before a prompt asks the server again. */
        const val REFRESH_MS = 10 * 60_000L
        private val SHANGHAI: ZoneId = ZoneId.of("Asia/Shanghai")
    }
}
