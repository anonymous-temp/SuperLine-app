package com.superline.core.personal

import com.wangzan101.mika.core.model.Part
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Writes are barriers. Identical reads in the same batch share one invocation. */
internal suspend fun dispatchPersonalTools(
    calls: List<Part.ToolCall>,
    readOnly: (Part.ToolCall) -> Boolean,
    execute: suspend (Part.ToolCall) -> Part.ToolResult,
    accept: suspend (Part.ToolCall, Part.ToolResult) -> Unit,
) {
    var index = 0
    while (index < calls.size) {
        val first = index
        while (index < calls.size && readOnly(calls[index])) index++
        if (index == first) {
            val call = calls[index++]
            accept(call, execute(call))
        } else {
            val group = calls.subList(first, index)
            coroutineScope {
                val unique = group.distinctBy { it.name to it.argsJson }.associate { call ->
                    (call.name to call.argsJson) to async { execute(call) }
                }
                for (call in group) {
                    accept(call, unique.getValue(call.name to call.argsJson).await().copy(callId = call.id))
                }
            }
        }
    }
}

internal fun personalToolProgress(name: String): String = when (name) {
    "ledger_query", "ledger_timeline", "baseline" -> "在查你最近的化验和记录…"
    "health_overview", "status_read", "patient_snapshot" -> "在查你最近的身体情况…"
    "sched_constraints", "sched_rollout", "booking_propose" -> "在查能约的时间…"
    "booking_submit", "trial_match_start" -> "等你确认…"
    "trial_prescreen", "trial_match_result" -> "在查试验资料…"
    "remember", "checkin", "ledger_add", "scale_submit", "ledger_correct" -> "在记…"
    "forget_memory", "update_memory" -> "在改记住的事…"
    "recall_history", "mem_recall" -> "在查以前的记录…"
    "news_for_me", "news_search" -> "在查最近的新进展…"
    "delegate_task" -> "我在手机上办…"
    else -> "正在办…"
}
