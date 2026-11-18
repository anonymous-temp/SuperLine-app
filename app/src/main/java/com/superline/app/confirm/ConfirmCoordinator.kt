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
    private val settled = LinkedHashMap<Pair<ConfirmRun, String>, ConfirmGrant>()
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
        if (!hasForeground()) return blocked("请打开 Super-Line 确认后再办。")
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
            settled[run to key]?.let { return it }
            if (key in inFlight) return blocked("正在核对提交结果，请先查看当前状态。")
        }
        if (!hasForeground()) return blocked("请打开 Super-Line 确认后再办。")
        val summary = load(operation)
        if (summary == ConfirmSummaryResult.Submitted) {
            journal.complete(key)
            return blocked("这份预约已提交，请查看预约记录。")
        }
        check(summary is ConfirmSummary)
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
                ConfirmChoice.Dismiss -> return blocked("他还没同意。请停止这项操作。")
                ConfirmChoice.Decline -> {
                    settle(run, key, ConfirmGrant.Declined)
                    try { decideOnServer(operation, false) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* The local refusal is binding even offline. */ }
                    return ConfirmGrant.Declined
                }
                ConfirmChoice.Approve -> {
                    if (load(operation) != summary) return blocked("确认内容已变化，请重新查看。")
                    currentCoroutineContext().ensureActive()
                    val requestId = previous ?: operation.suggestedRequestId
                    journal.save(key, requestId)
                    val token = decideOnServer(operation, true)?.takeIf(confirmationToken::matches)
                        ?: return blocked("确认凭证无效，请重新查看确认卡。")
                    synchronized(lock) { inFlight.add(key) }
                    return ConfirmGrant.Approved(token, requestId, checkSubmitted = {
                        when (operation.kind) {
                            ConfirmKind.Proposal -> load(operation) == ConfirmSummaryResult.Submitted
                            ConfirmKind.Trial -> recoverTrial(operation) == TrialRecovery.Submitted
                        }
                    }) { submitted ->
                        synchronized(lock) {
                            if (submitted) {
                                settle(run, key, blocked("这项操作已经提交，请查看办理结果。"))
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

    private fun settle(run: ConfirmRun, key: String, result: ConfirmGrant) = synchronized(lock) {
        settled[run to key] = result
        if (settled.size > 256) settled.remove(settled.keys.first())
        Unit
    }

    private fun blocked(text: String) = ConfirmGrant.Blocked(text)
    private fun hasForeground() = synchronized(lock) { foreground != null }
}
