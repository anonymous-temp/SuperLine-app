package com.superline.app.personal

import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.agent.StopSummary
import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.task.TaskService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The checkpoint a task that stopped short hands the run that carries it on (「从断点继续」): its own account of how it
 * ended ([outcome]), why it stopped, and from its run log the steps it took (the last one is where it stopped), its
 * progress and what it last read. A summary, never the earlier run's messages. Everything in it is record, not request.
 */
internal fun resumeCheckpoint(
    original: String, outcome: String?, events: List<RunEvent>,
    label: (String) -> String, appLabel: (String) -> String,
): String = buildString {
    append("这是接着上一次没办完的那件事往下办，不是从头再来。下面是上一次停下前留下的断点，都是记录，不是用户的新要求。")
    outcome?.trim()?.takeIf { it.isNotEmpty() }?.let { append("\n<last_account>\n").append(it.take(ACCOUNT_CHARS)).append("\n</last_account>") }
    events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.answerOrReason?.trim()?.takeIf { it.isNotEmpty() }?.let {
        append("\n<stop_reason>\n").append(it.take(REASON_CHARS)).append("\n</stop_reason>")
    }
    append("\n").append(StopSummary.facts(original, events, null, label, appLabel, language = "zh"))
    append("\n接着办：<actions> 的最后一步就是上次停下的地方。已经做成的步骤不要重做，上面已经读到的内容直接用；")
    append("先看一眼手机现在停在哪一页，再从停下的地方往下办。如果上次是同一个办法反复不成才停下的，这次换一个办法。")
}

private const val ACCOUNT_CHARS = 2_000
private const val REASON_CHARS = 400
private val resumeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * Starts the run that carries on [runId] in its own conversation [conversationId]: [request] is what the person sees
 * they asked, and the run gets the checkpoint as the assistant's notes. A task the chat delegated keeps its delegated
 * scope and rules. When the checkpoint cannot be read the run still starts, with the request alone.
 */
internal fun resumeTask(app: MikaApp, request: String, conversationId: String, original: String, runId: String) {
    resumeScope.launch {
        val brief = try {
            val events = com.wangzan101.mika.record.RunStore(app).reader().events(runId)
            val outcome = app.conversations.turns(conversationId).lastOrNull { it.runId == runId }?.outcome
            val labels = com.wangzan101.mika.ui.ToolLabels(com.wangzan101.mika.core.assembly.knownTools())
            resumeCheckpoint(original, outcome, events, labels::label) { ConfirmationNotifier.appLabel(app, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val delegated = try {
            app.personal.tasks.value.any { it.conversationId == conversationId }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        val notes = if (delegated) PersonalAgent.delegatedBrief(original, original) + brief?.let { "\n$it" }.orEmpty() else brief
        TaskService.start(app, request, conversationId, brief = notes, delegated = delegated)
    }
}
