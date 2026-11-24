package com.superline.app.net

import com.superline.core.mcp.visibleToolText
import com.superline.app.Product
import com.superline.core.mcp.parseObject
import com.superline.core.mcp.safeConfirmationJson
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.mcp.withoutConfirmationSchema
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.delay

/** Protect managed model input, visible streaming output and the parts handed to task persistence. */
class ManagedProxyModel(private val delegate: StreamingChatModel) : StreamingChatModel by delegate {
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        val prompt = productText(system)
        val history = messages.map(::safeMessage)
        val specs = tools.map(::productTool)
        val reply = retryStep { delegate.complete(prompt, history, specs) }
        return reply.copy(parts = reply.parts.map(::outputPart))
    }

    // Super-Line: The delegate must not receive this call directly: the same protection applies to a required-tool step.
    override suspend fun completeWithRequiredTool(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        val prompt = productText(system)
        val history = messages.map(::safeMessage)
        val specs = tools.map(::productTool)
        val reply = retryStep { delegate.completeWithRequiredTool(prompt, history, specs) }
        return reply.copy(parts = reply.parts.map(::outputPart))
    }

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        val prompt = productText(system)
        val history = messages.map(::safeMessage)
        val specs = tools.map(::productTool)
        val reply = retryStep(onRetry = { onText("") }) {
            delegate.completeStreaming(prompt, history, specs) { text ->
                val clean = safeConfirmationText(text)
                onText(visibleToolText(partialToken.replace(clean, ""), streaming = true))
            }
        }
        return reply.copy(parts = reply.parts.map(::outputPart))
    }

    private fun outputPart(part: Part): Part = when (val safe = safePart(part)) {
        is Part.Text -> safe.copy(text = visibleToolText(safe.text))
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
