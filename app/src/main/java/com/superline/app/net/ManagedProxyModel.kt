package com.superline.app.net

import com.wangzan101.mika.core.model.ChatRequestOptions
import com.superline.core.mcp.visibleToolText
import com.superline.core.personal.ActionReplyPolicy
import com.superline.app.Product
import com.superline.core.mcp.parseObject
import com.superline.core.mcp.safeConfirmationJson
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.mcp.withoutConfirmationSchema
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.delay

/** Protect managed model input, visible streaming output and the parts handed to task persistence. */
class ManagedProxyModel(private val delegate: StreamingChatModel, private val taskChat: Boolean = false) : StreamingChatModel by delegate {
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        complete(system, messages, tools, ChatRequestOptions())

    // Super-Line: Keep per-request policy across all fallback paths.
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>, options: ChatRequestOptions): ModelReply {
        val medicalRequest = medicalRequest(messages)
        val prompt = productText(system)
        val history = messages.map(::safeMessage)
        val specs = tools.map(::productTool)
        suspend fun generate() = delegate.complete(prompt, history, specs, options)
        val reply = if (options.jsonObject) generate() else retryStep { generate() }
        return reply.copy(parts = reply.parts.map { outputPart(it, medicalRequest) })
    }

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply = completeStreaming(system, messages, tools, ChatRequestOptions(), onText)

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, options: ChatRequestOptions, onText: (String) -> Unit,
    ): ModelReply {
        val medicalRequest = medicalRequest(messages)
        val prompt = productText(system)
        val history = messages.map(::safeMessage)
        val specs = tools.map(::productTool)
        val reply = retryStep(onRetry = { onText("") }) {
            delegate.completeStreaming(prompt, history, specs, options) { text ->
                val clean = safeConfirmationText(text)
                onText(visible(partialToken.replace(clean, ""), medicalRequest, streaming = true))
            }
        }
        return reply.copy(parts = reply.parts.map { outputPart(it, medicalRequest) })
    }

    private fun medicalRequest(messages: List<Message>) = taskChat &&
        messages.lastOrNull { it.role == Role.User }?.parts.orEmpty().filterIsInstance<Part.Text>()
            .any { ActionReplyPolicy.medicalCardRequest(it.text) }

    private fun visible(text: String, medicalRequest: Boolean, streaming: Boolean = false): String {
        val clean = visibleToolText(text, streaming)
        return if (taskChat) ActionReplyPolicy.stockCardText(clean, medicalRequest) else clean
    }

    private fun outputPart(part: Part, medicalRequest: Boolean): Part = when (val safe = safePart(part)) {
        is Part.Text -> safe.copy(text = visible(safe.text, medicalRequest))
        is Part.Thinking -> safe.copy(text = visibleToolText(safe.text))
        else -> safe
    }

    private suspend fun retryStep(onRetry: () -> Unit = {}, generate: suspend () -> ModelReply): ModelReply =
        try {
            generate()
        } catch (e: ModelError) {
            if (e !is ModelError.Network && e !is ModelError.StreamCut) throw e
            onRetry()
            delay(150)
            generate()
        }

    private fun safeMessage(message: Message) = message.copy(parts = message.parts.map(::safePart))

    private fun safePart(part: Part): Part = when (part) {
        is Part.Text -> part.copy(text = safeConfirmationText(part.text))
        is Part.Thinking -> part.copy(text = safeConfirmationText(part.text), opaque = part.opaque?.let(::safeConfirmationText))
        is Part.ToolCall -> part.copy(
            argsJson = parseObject(part.argsJson)?.let { safeConfirmationJson(it).toString() }
                ?: if ("confirm_token" in part.argsJson.lowercase()) "{}" else safeConfirmationText(part.argsJson),
            opaque = part.opaque?.let(::safeConfirmationText),
        )
        is Part.ToolResult -> part.copy(
            content = parseObject(part.content)?.let { safeConfirmationJson(it).toString() }
                ?: safeConfirmationText(part.content),
        )
        is Part.Image -> part
    }

    private fun productTool(tool: ToolSpec) = tool.copy(
        description = productText(tool.description),
        parametersJsonSchema = parseObject(tool.parametersJsonSchema)?.let { withoutConfirmationSchema(it).toString() }
            ?: safeConfirmationText(tool.parametersJsonSchema),
    )

    private fun productText(text: String): String = safeConfirmationText(BRAND.replace(text, Product.NAME))

    private companion object {
        val BRAND = Regex("(?<![A-Za-z0-9_./])Mika(?![A-Za-z0-9_/-])")
        val partialToken = Regex("(?:c|cf|cfm|cfm_[A-Za-z0-9_-]{0,31})$")
    }
}
