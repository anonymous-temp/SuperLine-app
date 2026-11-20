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
    val summary: ConfirmSummary,
    val previousAttempt: Boolean,
    val submitting: Boolean = false,
    val canDismiss: Boolean = false,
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
    private val enabled: () -> Boolean = { true },
    private val session: () -> Long? = { if (enabled()) 0L else null },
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

    private class Active(
        val challenge: String,
        val job: Job,
        val response: CompletableDeferred<ConfirmChoice>,
        val active: () -> Boolean,
        val persistDecline: () -> Unit,
    )

    /** Lab confirmation commits directly on the server, without an MCP grant. */
    suspend fun labs(
        summary: ConfirmSummary,
        active: () -> Boolean = enabled,
        persistDecline: () -> Unit = {},
        commit: suspend () -> LabReceipt,
    ): LabOutcome =
        queue.withLock {
            present(summary, previousAttempt = false, isActive = active, persistDecline = persistDecline,
                canDismiss = true) { choice ->
                when (choice) {
                    ConfirmChoice.Approve -> LabOutcome.Written(commit())
                    ConfirmChoice.Decline -> LabOutcome.Declined
                    ConfirmChoice.Dismiss -> LabOutcome.Dismissed
                    null -> LabOutcome.TimedOut
                }
            } ?: LabOutcome.Unavailable
        }

    fun foreground(owner: Any, present: Boolean) = synchronized(lock) {
        if (present) foreground = owner
        else if (foreground === owner) foreground = null
    }

    internal fun cancelPending() = synchronized(lock) { active?.job?.cancel() }

    fun decide(owner: Any, challenge: String, choice: ConfirmChoice): Boolean = synchronized(lock) {
        val request = active ?: return false
        if (!enabled() || !request.active() || foreground !== owner || request.challenge != challenge || !request.job.isActive ||
            request.response.isCompleted) return false
        val card = _pending.value ?: return false
        if (choice == ConfirmChoice.Approve && !card.summary.canApprove) return false
        if (choice == ConfirmChoice.Decline && runCatching(request.persistDecline).isFailure) return false
        _pending.value = card.copy(submitting = true)
        request.response.complete(choice)
    }

    suspend fun await(run: ConfirmRun, operation: ConfirmOperation): ConfirmGrant {
        val openingSession = session() ?: return blocked(ConfirmFeedback.NoCard)
        return try {
            // API calls have their own deadline. Keep a separate window for the patient's decision.
            withTimeoutOrNull(waitMs + 40_000) {
                queue.withLock { request(run, operation) { session() == openingSession } }
            } ?: blocked(ConfirmFeedback.TimedOut)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            blocked(ConfirmFeedback.Unverified)
        }
    }

    private suspend fun request(run: ConfirmRun, operation: ConfirmOperation, active: () -> Boolean): ConfirmGrant {
        if (!active()) return blocked(ConfirmFeedback.NoCard)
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
            if (key in inFlight) return blocked(ConfirmFeedback.Unverified)
        }
        if (!hasForeground()) return blocked(ConfirmFeedback.NoCard)
        val summary = when (val result = loadSummary(operation)) {
            is ConfirmSummaryResult.BookingSubmitted -> {
                journal.complete(key)
                return ConfirmGrant.Submitted(result.result)
            }
            ConfirmSummaryResult.BookingCancelled -> return ConfirmGrant.Closed
            is ConfirmSummary -> result
        }
        val previous = journal.requestId(key)
        if (previous != null && operation.kind == ConfirmKind.Trial) {
            when (recoverTrial(operation)) {
                TrialRecovery.Unknown -> return blocked(ConfirmFeedback.Unverified)
                TrialRecovery.Submitted -> {
                    journal.complete(key)
                    return blocked(ConfirmFeedback.TrialStarted)
                }
                TrialRecovery.None -> Unit
            }
        }
        return present(summary, previousAttempt = previous != null, isActive = active) { choice ->
            when (choice) {
                null -> blocked(ConfirmFeedback.TimedOut).also { settle(run, key, it) }
                ConfirmChoice.Dismiss -> blocked(ConfirmFeedback.Dismissed).also { settle(run, key, it) }
                ConfirmChoice.Decline -> {
                    settle(run, key, ConfirmGrant.Declined)
                    if (operation.kind == ConfirmKind.Proposal) {
                        setBookingState(operation.ref, BookingStatus.Cancelled)
                        runCatching { journal.decline(key) }
                    }
                    try { decideOnServer(operation, false) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* The local refusal is binding even offline. */ }
                    ConfirmGrant.Declined
                }
                ConfirmChoice.Approve -> {
                    if (loadSummary(operation) != summary) return@present blocked(ConfirmFeedback.Changed)
                    currentCoroutineContext().ensureActive()
                    if (!active()) return@present blocked(ConfirmFeedback.NoCard)
                    val requestId = previous ?: operation.suggestedRequestId
                    journal.save(key, requestId)
                    val token = decideOnServer(operation, true)?.takeIf(confirmationToken::matches)
                        ?: return@present blocked(ConfirmFeedback.Invalid)
                    synchronized(lock) { inFlight.add(key) }
                    ConfirmGrant.Approved(token, requestId,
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
                                } else settle(run, key, blocked(ConfirmFeedback.TrialStarted))
                                runCatching { journal.complete(key) }
                            }
                            inFlight.remove(key)
                        }
                    }
                }
            }
        } ?: blocked(ConfirmFeedback.NoCard)
    }

    private suspend inline fun <T> present(
        summary: ConfirmSummary,
        previousAttempt: Boolean,
        noinline isActive: () -> Boolean = enabled,
        noinline persistDecline: () -> Unit = {},
        canDismiss: Boolean = false,
        resolve: (ConfirmChoice?) -> T,
    ): T? {
        val parent = checkNotNull(currentCoroutineContext()[Job])
        val response = CompletableDeferred<ConfirmChoice>()
        val request = Active(UUID.randomUUID().toString(), parent, response, isActive, persistDecline)
        synchronized(lock) {
            if (!enabled() || !isActive() || foreground == null) return null
            ConfirmInputGuard.showing = true
            active = request
            _pending.value = PendingConfirm(request.challenge, summary, previousAttempt, canDismiss = canDismiss)
        }
        return try {
            val choice = withTimeoutOrNull(waitMs) { response.await() }
            if (!enabled() || !isActive()) null else resolve(choice)
        } finally {
            synchronized(lock) {
                active = null
                _pending.value = null
                ConfirmInputGuard.showing = false
            }
        }
    }

    suspend fun refreshBookingStatus(ref: String) {
        if (!enabled()) return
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
