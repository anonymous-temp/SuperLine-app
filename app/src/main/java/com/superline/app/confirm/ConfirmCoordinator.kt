package com.superline.app.confirm

import com.superline.core.mcp.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal enum class TrialRecovery { None, Submitted, Unknown }
internal enum class ConfirmChoice { Approve, Decline, Dismiss }

internal data class PendingConfirm(
    val challenge: String,
    val run: ConfirmRun,
    val summary: ConfirmSummary,
    val previousAttempt: Boolean,
    val submitting: Boolean = false,
)

internal interface ConfirmJournal {
    fun requestId(key: String): String?
    fun save(key: String, requestId: String)
    fun complete(key: String)
    fun declined(key: String): Boolean
    fun decline(key: String)
}

internal class ConfirmCoordinator(
    private val load: suspend (ConfirmOperation) -> ConfirmSummaryResult,
    private val decideOnServer: suspend (ConfirmOperation, Boolean) -> String?,
    private val journal: ConfirmJournal,
    private val waitMs: Long = 120_000,
    private val recoverTrial: suspend (ConfirmOperation) -> TrialRecovery = { TrialRecovery.None },
) {
    private val queue = Mutex()
    private val lock = Any()
    private val _pending = MutableStateFlow<PendingConfirm?>(null)
    val pending = _pending.asStateFlow()
    private val _bookingStates = MutableStateFlow<Map<String, BookingStatus>>(emptyMap())
    val bookingStates = _bookingStates.asStateFlow()
    private val settled = LinkedHashMap<Pair<ConfirmRun, String>, ConfirmGrant>()
    private val submittedBookings = LinkedHashMap<String, ConfirmGrant.Submitted>()
    private val inFlight = mutableSetOf<String>()
    private var foreground: Any? = null
    private var active: Active? = null

    private class Active(val challenge: String, val job: Job, val response: CompletableDeferred<ConfirmChoice>)

    fun foreground(owner: Any, present: Boolean) = synchronized(lock) {
        if (present) foreground = owner
        else if (foreground === owner) foreground = null
    }

    fun decide(owner: Any, challenge: String, choice: ConfirmChoice): Boolean = synchronized(lock) {
        val request = active ?: return false
        if (foreground !== owner || request.challenge != challenge || !request.job.isActive ||
            request.response.isCompleted) return false
        _pending.value = _pending.value?.copy(submitting = true)
        request.response.complete(choice)
    }

    suspend fun await(run: ConfirmRun, operation: ConfirmOperation): ConfirmGrant {
        return try {
            // API calls have their own deadline. Keep a separate window for the patient's decision.
            withTimeoutOrNull(waitMs + 40_000) { queue.withLock { request(run, operation) } }
                ?: blocked("确认已超时，请重新查看确认卡。")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            blocked("现在无法完成确认，请查看这项操作的当前状态。")
        }
    }

    private suspend fun request(run: ConfirmRun, operation: ConfirmOperation): ConfirmGrant {
        val key = "${operation.kind.wireName}:${operation.ref}"
        synchronized(lock) {
            if (operation.kind == ConfirmKind.Proposal) {
                submittedBookings[operation.ref]?.let { return it }
                if (journal.declined(key)) {
                    setBookingState(operation.ref, BookingStatus.Cancelled)
                    return ConfirmGrant.Declined
                }
            }
            settled[run to key]?.let { return it }
            if (key in inFlight) return blocked("正在核对提交结果，请先查看当前状态。")
        }
        if (!hasForeground()) return blocked("请打开 Super-Line 确认后再办。")
        val summary = when (val result = loadSummary(operation)) {
            is ConfirmSummaryResult.BookingSubmitted -> {
                journal.complete(key)
                return ConfirmGrant.Submitted(result.result)
            }
            ConfirmSummaryResult.BookingCancelled -> return ConfirmGrant.Declined
            is ConfirmSummary -> result
        }
        val previous = journal.requestId(key)
        if (previous != null && operation.kind == ConfirmKind.Trial) {
            when (recoverTrial(operation)) {
                TrialRecovery.Unknown -> return blocked("正在核对提交结果，请先查看当前状态。")
                TrialRecovery.Submitted -> {
                    journal.complete(key)
                    return blocked("这项试验已在核对或已完成，请查看核对结果。")
                }
                TrialRecovery.None -> Unit
            }
        }
        val parent = checkNotNull(currentCoroutineContext()[Job])
        val response = CompletableDeferred<ConfirmChoice>()
        val request = Active(UUID.randomUUID().toString(), parent, response)
        synchronized(lock) {
            if (foreground == null) return blocked("请打开 Super-Line 确认后再办。")
            ConfirmInputGuard.showing = true
            active = request
            _pending.value = PendingConfirm(request.challenge, run, summary, previous != null)
        }
        try {
            when (withTimeoutOrNull(waitMs) { response.await() }) {
                null -> return blocked("确认已超时，请重新查看确认卡。")
                ConfirmChoice.Dismiss -> return blocked("他还没同意。请停止这项操作。").also { settle(run, key, it) }
                ConfirmChoice.Decline -> {
                    settle(run, key, ConfirmGrant.Declined)
                    if (operation.kind == ConfirmKind.Proposal) {
                        setBookingState(operation.ref, BookingStatus.Cancelled)
                        runCatching { journal.decline(key) }
                    }
                    try { decideOnServer(operation, false) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* The local refusal is binding even offline. */ }
                    return ConfirmGrant.Declined
                }
                ConfirmChoice.Approve -> {
                    if (loadSummary(operation) != summary) return blocked("确认内容已变化，请重新查看。")
                    currentCoroutineContext().ensureActive()
                    val requestId = previous ?: operation.suggestedRequestId
                    journal.save(key, requestId)
                    val token = decideOnServer(operation, true)?.takeIf(confirmationToken::matches)
                        ?: return blocked("确认凭证无效，请重新查看确认卡。")
                    synchronized(lock) { inFlight.add(key) }
                    return ConfirmGrant.Approved(token, requestId,
                        checkSubmitted = { recoverTrial(operation) == TrialRecovery.Submitted },
                        recoverBooking = {
                            when (val recovered = load(operation)) {
                                is ConfirmSummaryResult.BookingSubmitted -> recovered.result
                                ConfirmSummaryResult.BookingCancelled -> {
                                    setBookingState(operation.ref, BookingStatus.Cancelled)
                                    null
                                }
                                is ConfirmSummary -> null
                            }
                        },
                        bookingItems = summary.bookingItems,
                    ) { receipt ->
                        synchronized(lock) {
                            if (receipt != null) {
                                if (operation.kind == ConfirmKind.Proposal) {
                                    rememberBooking(operation.ref, ConfirmGrant.Submitted(receipt))
                                } else settle(run, key, blocked("这项操作已经提交，请查看办理结果。"))
                                runCatching { journal.complete(key) }
                            }
                            inFlight.remove(key)
                        }
                    }
                }
            }
        } finally {
            synchronized(lock) {
                active = null
                _pending.value = null
                ConfirmInputGuard.showing = false
            }
        }
    }

    suspend fun refreshBookingStatus(ref: String) {
        try {
            if (journal.declined("proposal:$ref")) setBookingState(ref, BookingStatus.Cancelled)
            if (_bookingStates.value[ref] !in setOf(BookingStatus.Submitted, BookingStatus.Cancelled)) {
                loadSummary(ConfirmOperation(ConfirmKind.Proposal, ref, "confirm-$ref"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // An unreadable server status is left unknown until the next view.
        }
    }

    private suspend fun loadSummary(operation: ConfirmOperation): ConfirmSummaryResult = load(operation).also { result ->
        if (operation.kind == ConfirmKind.Proposal) when (result) {
            is ConfirmSummary -> setBookingState(operation.ref, BookingStatus.Pending)
            is ConfirmSummaryResult.BookingSubmitted -> rememberBooking(operation.ref, ConfirmGrant.Submitted(result.result))
            ConfirmSummaryResult.BookingCancelled -> setBookingState(operation.ref, BookingStatus.Cancelled)
        }
    }

    private fun rememberBooking(ref: String, grant: ConfirmGrant.Submitted) = synchronized(lock) {
        submittedBookings.putIfAbsent(ref, grant)
        if (submittedBookings.size > 256) submittedBookings.remove(submittedBookings.keys.first())
        setBookingState(ref, BookingStatus.Submitted)
    }

    private fun setBookingState(ref: String, status: BookingStatus) = synchronized(lock) {
        val states = _bookingStates.value
        val previous = states[ref]
        if (previous == BookingStatus.Submitted || previous == BookingStatus.Cancelled && status == BookingStatus.Pending) return
        _bookingStates.value = (states + (ref to status)).entries.toList().takeLast(256).associate { it.toPair() }
    }

    private fun settle(run: ConfirmRun, key: String, result: ConfirmGrant) = synchronized(lock) {
        settled[run to key] = result
        if (settled.size > 256) settled.remove(settled.keys.first())
        Unit
    }

    private fun blocked(text: String) = ConfirmGrant.Blocked(text)
    private fun hasForeground() = synchronized(lock) { foreground != null }
}
