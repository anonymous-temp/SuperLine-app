package com.wangzan101.mika.core.model

// Super-Line: Options apply to one generation, including its transport retries.
data class ChatRequestOptions(val function: String? = null, val thinking: Boolean? = null, val jsonObject: Boolean = false) {
    internal fun restricted(tools: List<ToolSpec>) = function?.let { name ->
        listOf(tools.single { it.name == name })
    } ?: tools
}

interface ChatModel {
    val capabilities: Capabilities

    /** 模型名,只用于记录。 */
    val name: String get() = ""

    /** 失败时抛 [ModelError]。 */
    suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply

    // Super-Line: Legacy providers use restricted auto. The caller validates the returned call.
    suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>, options: ChatRequestOptions): ModelReply =
        complete(system, messages, options.restricted(tools))
}

/** 支持逐段文字的模型；不支持的实现继续走 [ChatModel.complete]。 */
interface StreamingChatModel : ChatModel {
    /** [onText] 收到的是本次请求已生成的可见文字全文；不包含模型私有思考或工具参数。 */
    suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply

    // Super-Line: Preserve streaming for providers using the restricted auto fallback.
    suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, options: ChatRequestOptions, onText: (String) -> Unit,
    ): ModelReply = completeStreaming(system, messages, options.restricted(tools), onText)
}
