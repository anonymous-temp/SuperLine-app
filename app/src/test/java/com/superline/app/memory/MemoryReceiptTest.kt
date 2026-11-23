package com.superline.app.memory

import com.superline.core.personal.MemoryStage
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.personal.PersonalMessage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class MemoryReceiptTest {
    @Test fun savingPendingReadableAndBusinessRefusalStayDistinct() = runTest {
        val user = PersonalMessage("u", "user", "记住，我喜欢听京剧", 1)
        var data = """{"status":"saving"}"""
        val calls = mutableListOf<String>()
        val memory = ServerPersonalMemory({ true }, { "patient" }) { name, args ->
            calls += name
            if (name == "mem_recall") {
                McpResult("""{"ok":true,"data":{"items":[{"line_id":"mem:123","text":"我喜欢听京剧"}]}}""")
            } else {
                assertEquals(JsonPrimitive("same-key"), args["request_id"])
                McpResult("""{"ok":true,"data":$data}""")
            }
        }
        suspend fun write() = memory.write("我喜欢听京剧", listOf(user), "same-key")
        suspend fun stage() = write().stage
        assertEquals(MemoryStage.Saving, stage())
        data = """{"status":"remembered","line_id":"mem:pending:1","pending":true}"""
        assertEquals(MemoryStage.PendingSync, stage())
        assertEquals("记下了：我喜欢听京剧。", write().message)
        data = """{"status":"not_remembered"}"""
        assertEquals(MemoryStage.NotRemembered, stage())
        data = """{"status":"remembered"}"""
        assertEquals(MemoryStage.Unknown, stage())
        data = """{"status":"remembered","line_id":"mem:123"}"""
        assertEquals(MemoryStage.Readable, stage())
        assertEquals(List(6) { "mem_remember" } + "mem_recall", calls)
    }
}
