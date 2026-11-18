package com.superline.app.net

import com.superline.app.Product
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec

/** Rebrand upstream instructions at the proxy boundary while keeping patient messages and tool names intact. */
class ManagedProxyModel(private val delegate: StreamingChatModel) : StreamingChatModel by delegate {
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
        delegate.complete(productText(system), messages, tools.map(::productTool))

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ) = delegate.completeStreaming(productText(system), messages, tools.map(::productTool), onText)

    private fun productTool(tool: ToolSpec) = tool.copy(description = productText(tool.description))

    private fun productText(text: String): String = BRAND.replace(text, Product.NAME)

    private companion object {
        val BRAND = Regex("(?<![A-Za-z0-9_./])Mika(?![A-Za-z0-9_/-])")
    }
}
