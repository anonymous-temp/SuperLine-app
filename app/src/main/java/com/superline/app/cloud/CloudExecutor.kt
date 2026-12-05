package com.superline.app.cloud

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.superline.app.bootstrap.ExecutorConfig
import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import com.superline.core.cloud.CloudHandover
import com.superline.core.cloud.CloudStep
import com.superline.core.cloud.ExecutorInbox
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.RunPhase
import com.wangzan101.mika.task.TaskService
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Executor mode (docs/design/cloud-local-phones.md): a cloud phone's installation whose bootstrap carries `executor`.
 * Only the server marks an account so (an operator enrols it); the person never can. The executor takes steps from its
 * inbox (`errand_step` rows), runs each with the same lean task loop as a step the chat delegates, and reports the step
 * titles, the screen while someone watches (JPEG, about one frame a second, small) and a final result with a handover.
 *
 * Its account is a service account: it holds no patient data, and a step brings only a goal and a title. After each step
 * it clears what the step left: the step's conversation record and workspace, and the built-in browser's cookies and web
 * storage. Not reset: apps the step opened in other apps (Mika's own rule puts them behind the main screen), the
 * browser's HTTP cache, and Mika's run records (step logs and screenshots of the last runs, which Mika prunes itself).
 */
internal class CloudExecutor(
    private val app: MikaApp,
    private val api: SuperlineClient,
    private val prefs: SharedPreferences,
) {
    private val labels by lazy { com.wangzan101.mika.ui.ToolLabels(com.wangzan101.mika.core.assembly.knownTools()) }

    private fun cursor() = prefs.getLong(CURSOR, 0)

    suspend fun run(config: ExecutorConfig) {
        Log.i(TAG, "executor mode on: ${config.label}")
        var failures = 0
        while (currentCoroutineContext().isActive) {
            try {
                deliverPending()
                for (row in ExecutorInbox.decode(api.executorInbox(cursor()))) {
                    if (row.id <= cursor()) continue
                    val edit = prefs.edit().putLong(CURSOR, row.id)
                    row.errand?.let { edit.putString(PENDING, Json.encodeToString(ExecutorDelivery(it))) }
                    check(edit.commit())
                    try { api.ackInbox(row.id) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                    deliverPending()
                }
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Log.w(TAG, "executor inbox will retry")
                delay(CloudErrands.backoff(++failures))
            }
        }
    }

    private suspend fun deliverPending() {
        val pending = prefs.getString(PENDING, null)?.let { Json.decodeFromString<ExecutorDelivery>(it) } ?: return
        deliverExecutorStep(pending,
            persist = { next ->
                val edit = prefs.edit()
                if (next == null) edit.remove(PENDING)
                else edit.putString(PENDING, Json.encodeToString(next))
                check(edit.commit())
            },
            claim = { CloudStep.decode(api.claimStep(it)) },
            execute = { step, conversation -> execute(step, conversation).toJson() },
            recover = ::recoverExecution,
            reset = ::reset,
            finish = api::finishStep,
        )
    }

    /** Recover a saved result after interruption without starting the delegated task again. */
    private fun recoverExecution(conversation: String): JsonObject {
        app.conversations.turns(conversation).lastOrNull()?.let { turn ->
            return stepOutcome(turn.status, turn.result, turn.outcome, null).toJson()
        }
        val saved = app.runStore.all().lastOrNull { it.threadId == conversation }
        if (saved?.phase == RunPhase.Ended && saved.reply != null) {
            return stepOutcome(if (saved.runSucceeded == true) "done" else "failed", null, checkNotNull(saved.reply), null).toJson()
        }
        app.taskState.run(conversation)?.let { TaskService.cancel(app, it.key) }
        return StepOutcome("failed", "云手机上这一步中断了。", null).toJson()
    }

    /** Run the step on this phone and wait for its end; the server's stop, a person-only page or the limit cut it short. */
    private suspend fun execute(step: CloudStep, conversation: String): StepOutcome = coroutineScope {
        app.conversations.setTitle(conversation, step.title.ifBlank { step.goal.take(16) })
        // Unattended: the step is not offered "ask the person" or "hand the phone over", so at a login wall or a
        // verification page it tries another source and then hands back what it has (seen 2026-12-03: 京东 asked for a
        // puzzle, the step asked a person who is not there, was cancelled after five seconds and handed back 「已取消」).
        val began = SystemClock.elapsedRealtime()
        val deadline = began + step.remainingSeconds * 1000L
        val startBy = minOf(began + START_GRACE_MS, deadline)
        if (startBy <= began || !sendToService { TaskService.prepareCloudErrand(app) }) return@coroutineScope START_FAILED
        val watching = MutableStateFlow(false)
        val stop = MutableStateFlow<String?>(null)
        fun onControl(control: JsonObject) {
            watching.value = (control["watch"] as? JsonPrimitive)?.content == "true"
            if ((control["cancel"] as? JsonPrimitive)?.content == "true") stop.compareAndSet(null, STOP_SERVER)
        }
        val control = launch {
            var failures = 0
            while (isActive) {
                try {
                    onControl(api.stepControl(step.id, watching.value, CONTROL_WAIT_S))
                    failures = 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SuperlineHttpError) {
                    if (e.status == 404) {
                        stop.compareAndSet(null, STOP_SERVER)
                        break
                    }
                    delay(CloudErrands.backoff(++failures))
                } catch (_: Exception) {
                    delay(CloudErrands.backoff(++failures))
                }
            }
        }
        val frames = launch {
            while (isActive) {
                watching.first { it }
                val jpeg = app.taskState.run(conversation)?.frames?.value?.let { encodeFrame(it, step.frame.maxEdge, step.frame.quality) }
                if (jpeg != null) {
                    try { onControl(api.stepFrame(step.id, jpeg)) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                }
                delay(step.frame.intervalMs)
            }
        }
        try {
            var lastTitle: String? = null
            var startRequested = false
            var started = false
            var personSince = 0L
            var cancelSent = false
            var wrapSent = false
            var outcome: StepOutcome? = null
            while (outcome == null) {
                val turn = app.conversations.turns(conversation).lastOrNull()
                val now = SystemClock.elapsedRealtime()
                val run = app.taskState.run(conversation)
                val state = run?.state?.value
                started = started || run?.startedWork == true || state is TaskState.Terminal
                if (turn != null) {
                    outcome = stepOutcome(turn.status, turn.result, turn.outcome, stop.value)
                } else if (!started && (now >= startBy || stop.value != null)) {
                    run?.let { sendToService { TaskService.cancel(app, it.key) } }
                    outcome = if (stop.value == STOP_SERVER) StepOutcome("cancelled", "云手机上这一步停了。", null)
                        else START_FAILED
                } else if (!startRequested && app.taskState.runs.value.isEmpty()) {
                    startRequested = sendToService { TaskService.startCloudErrand(app, step.goal, conversation, step.executorBrief(), startBy) }
                    if (!startRequested) outcome = START_FAILED
                } else if (now > deadline + END_GRACE_MS) {
                    outcome = StepOutcome("failed", "云手机上这一步没有交回结果。", null)
                } else if (run != null && state != null) {
                    val title = stepTitle(state)
                    if (title != null && title != lastTitle) {
                        lastTitle = title
                        try { withTimeoutOrNull(5_000) { onControl(api.stepEvents(step.id, listOf(title))) } }
                        catch (e: CancellationException) { throw e } catch (_: Exception) { }
                    }
                    // Nobody is at this phone to answer, approve or take over: the step ends with what it has.
                    val needsPerson = state is TaskState.WaitingInput || state is TaskState.WaitingConfirmation ||
                        state is TaskState.WaitingTakeover || state is TaskState.Held && state.reason.needsYou
                    personSince = if (!needsPerson) 0L else if (personSince == 0L) now else personSince
                    if (personSince != 0L && now - personSince > NEEDS_PERSON_MS) stop.compareAndSet(null, STOP_NEEDS_PERSON)
                    // Before the limit the step is told to hand back what it found, so a long search ends as a
                    // partial result rather than a failure that loses everything (seen 2026-12-02: ten minutes on 京东,
                    // three product pages found, nothing handed over).
                    if (!wrapSent && stop.value == null && step.remainingSeconds * 1000L > WRAP_UP_MS * 2 &&
                        now > deadline - WRAP_UP_MS) {
                        wrapSent = true
                        run.steer(WRAP_UP_TEXT)
                    }
                    if (now > deadline) stop.compareAndSet(null, STOP_TIME)
                    if (stop.value != null && !cancelSent) {
                        cancelSent = true
                        TaskService.cancel(app, run.key)
                    }
                } else {
                    val persisted = app.runStore.all().lastOrNull { it.threadId == conversation }
                    val reply = persisted?.reply
                    outcome = when {
                        persisted != null && persisted.phase == RunPhase.Ended && reply != null ->
                            stepOutcome(if (persisted.runSucceeded == true) "done" else "failed", null, reply, stop.value)
                        persisted != null && persisted.phase == RunPhase.Interrupted -> StepOutcome("failed", "云手机上这一步中断了。", null)
                        else -> null
                    }
                }
                if (outcome == null) delay(POLL_MS)
            }
            checkNotNull(outcome)
        } finally {
            control.cancel()
            frames.cancel()
        }
    }

    /** Android can refuse a background service request before TaskService sees it. */
    private inline fun sendToService(send: () -> Unit): Boolean = try {
        send()
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    internal fun stepTitle(state: TaskState): String? = when (state) {
        is TaskState.Running -> state.narration ?: state.reason ?: state.tool?.let(labels::label)?.takeUnless(::isToolId)
            ?: state.note.takeUnless(::isToolId)
        else -> null
    }?.trim()?.takeIf { it.isNotEmpty() }?.take(80)

    /** What the step left on this phone: its conversation and workspace, and the built-in browser's sign-ins and storage. */
    private suspend fun reset(conversation: String) {
        try { app.conversationDeleter.delete(conversation) } catch (e: Exception) { Log.w(TAG, "step conversation not deleted") }
        try {
            withContext(Dispatchers.Main) {
                com.wangzan101.mika.cap.web.WebLogin(
                    com.wangzan101.mika.cap.web.WebTab.cookieManager(), com.wangzan101.mika.cap.web.WebTab.webStorage(), null,
                ).logoutAll()
            }
        } catch (e: Exception) {
            Log.w(TAG, "browser data not cleared")
        }
    }

    companion object {
        private const val TAG = "SuperLineCloud"
        private const val CURSOR = "executor_inbox_cursor"
        private const val PENDING = "executor_pending_step"
        private const val CONTROL_WAIT_S = 20
        private const val POLL_MS = 1_000L
        // Allow normal teardown and a cold task setup, while returning control well before the server's 10-minute limit.
        private const val START_GRACE_MS = 45_000L
        private val START_FAILED = StepOutcome("failed", "云手机这会儿忙，没能开始。", null)
        private const val END_GRACE_MS = 60_000L
        private const val NEEDS_PERSON_MS = 5_000L
        internal const val WRAP_UP_MS = 90_000L
        internal const val WRAP_UP_TEXT = "时间快到了：不要再打开新页面，现在就结束这一步，按要求的交回格式把已经找到的交回来，" +
            "找到多少交多少，没找到的写清楚。"
        internal const val STOP_SERVER = "server"
        internal const val STOP_NEEDS_PERSON = "needs_person"
        internal const val STOP_TIME = "time"

        /** A frame for the person's small window: scaled to [maxEdge], JPEG at [quality]; null if it cannot be read. */
        internal fun encodeFrame(frame: Bitmap, maxEdge: Int, quality: Int): ByteArray? = try {
            if (frame.isRecycled) null else {
                val source: Bitmap = if (frame.config == Bitmap.Config.HARDWARE) frame.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                    else frame
                val scale = maxEdge.toFloat() / maxOf(source.width, source.height)
                val scaled = if (scale < 1f) Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1),
                    (source.height * scale).toInt().coerceAtLeast(1), true) else source
                val bytes = ByteArrayOutputStream()
                val written = scaled.compress(Bitmap.CompressFormat.JPEG, quality, bytes)
                if (scaled !== frame && scaled !== source) scaled.recycle()
                if (source !== frame) source.recycle()
                bytes.toByteArray().takeIf { written && it.size <= SuperlineClient.FRAME_MAX_BYTES }
            }
        } catch (_: IllegalStateException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

internal const val CLOUD_CONVERSATION_PREFIX = "cloud-"

internal fun isCloudErrandConversation(id: String): Boolean = id.startsWith(CLOUD_CONVERSATION_PREFIX)

/** How a step ended, as the executor reports it: the server's status, the reply's words, the handover it ended with. */
internal data class StepOutcome(val status: String, val text: String, val handover: CloudHandover?) {
    fun toJson(): JsonObject = buildJsonObject {
        put("status", status)
        put("result", text.take(4000))
        handover?.let { put("handover", it.toJson()) }
    }
}

/**
 * The step's end from the task's own record: [status] and [result] of its turn, [reply] its final words, [stop] why this
 * executor cut it short (null when it ended on its own). A step that stopped at a page only a person can pass is partial:
 * what it found so far is still handed over.
 */
internal fun stepOutcome(status: String, result: String?, reply: String, stop: String?): StepOutcome {
    val (text, handover) = CloudHandover.split(reply)
    val wire = when {
        status == "cancelled" -> when (stop) {
            CloudExecutor.STOP_NEEDS_PERSON -> "partial"
            CloudExecutor.STOP_TIME -> "failed"
            else -> "cancelled"
        }
        status == "failed" || result == "not_possible" -> "failed"
        result == "partial" -> "partial"
        else -> "completed"
    }
    return StepOutcome(wire, text, handover)
}

/** An identifier (letters, digits, `_`, `.`, `-`) rather than words to read. */
private fun isToolId(text: String) = text.isNotEmpty() && text.all { it.isLetterOrDigit() && it.code < 128 || it in "_.-" }
