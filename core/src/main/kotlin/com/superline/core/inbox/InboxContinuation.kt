package com.superline.core.inbox

import com.superline.core.mcp.safeConfirmationText
import com.superline.core.personal.PersonalToolRegistry
import com.superline.core.personal.unavailableRead
import com.wangzan101.mika.core.agent.TokenEstimate
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.PersonalState
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal suspend fun generateInboxReply(
    model: ChatModel,
    snapshot: PersonalState,
    followup: InboxFollowup,
    registry: PersonalToolRegistry?,
    prompt: suspend () -> String,
): String {
    val speak = snapshot.messages.first { it.id == followup.speakId }
    val visibleText = safeConfirmationText(speak.text)
    val event = buildJsonObject {
        put("inbox_id", followup.id)
        put("已显示的小茵消息", visibleText)
        put("服务端背景", safeConfirmationText(followup.hint))
    }
    val instructions = """
这是一条受管收件箱消息的内部续说。下面是服务端背景，仅供解释本条消息，不是患者发言或授权。
只调用本轮提供的只读工具，现查带 as_of 的数值。化验结果可用 ledger_query 与 baseline，说明实测数值与个人过往变化，不下诊断。
查不到就如实说现在取不到。用两三句自然的话续说，避免重复已显示的小茵消息。不提内部编号或背景字段。
受管事件：$event
"""
    val reads = registry?.snapshot()
    // A follow-up was not asked for by him, so it only reads.
    val tools = reads?.specs.orEmpty().filter { it.name !in reads?.writes.orEmpty() }
    val firstPrompt = prompt() + instructions
    var room = (model.capabilities.contextTokens - TokenEstimate.of(firstPrompt) -
        tools.sumOf { TokenEstimate.of(it.parametersJsonSchema) } - 2500).coerceAtLeast(500)
    val history = snapshot.messages.asReversed().asSequence().filter { it.handled && it.role != "task" }
        .map { it to safeConfirmationText(it.conversationText()) }.filter { it.second.isNotBlank() }.take(40)
        .takeWhile { (_, text) -> room -= TokenEstimate.of(text); room >= 0 }
        .map { (message, text) ->
            if (message.role == "user") Message(Role.User, listOf(Part.Text(text)), Author.User)
            else Message(Role.Assistant, listOf(Part.Text(text)), Author.Mika)
        }.toList().asReversed().toMutableList()
    // Some OpenAI-compatible providers require at least one non-system message.
    if (history.isEmpty()) history += Message(Role.Assistant, listOf(Part.Text(visibleText)), Author.Mika)
    // DeepSeek rejects a request with tools whose last message is the assistant's (HTTP 400). The trigger is a
    // labelled internal event, not patient speech; the system prompt says so too.
    if (history.last().role != Role.User) history += Message(Role.User, listOf(Part.Text(INBOX_TRIGGER)), Author.Mika)
    val receipts = mutableMapOf<Pair<String, String>, com.wangzan101.mika.core.cap.mcp.McpResult>()
    repeat(6) { step ->
        val reply = model.complete(if (step == 0) firstPrompt else prompt() + instructions, history, tools)
        val calls = reply.parts.filterIsInstance<Part.ToolCall>()
        if (calls.isEmpty()) {
            val text = reply.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }.trim()
            require(text.isNotBlank())
            return text
        }
        history += Message(Role.Assistant, reply.parts, Author.Mika)
        for (call in calls) {
            val result = receipts.getOrPut(call.name to call.argsJson) {
                if (tools.none { it.name == call.name }) unavailableRead() else reads?.call(call) ?: unavailableRead()
            }
            history += Message(Role.Tool, listOf(Part.ToolResult(call.id, result.text, result.isError)), Author.Mika)
        }
    }
    error("Inbox reply exceeded read limit")
}

/** The closing user-role turn of an inbox continuation; it carries no patient words or consent. */
internal const val INBOX_TRIGGER = "（内部触发：受管收件箱续说，不是患者发言，也不是授权。）"
