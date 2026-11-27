package com.superline.app.confirm

import com.superline.core.mcp.confirmationToken
import com.wangzan101.mika.cap.sandbox.JVM_GATE
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.WorkspaceKey
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.export.ExportRedactor
import com.wangzan101.mika.core.export.RedactionLevel
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.workspace.SandboxPaths
import com.wangzan101.mika.core.workspace.SandboxTree
import com.wangzan101.mika.mcp.ConversationMcpResultStore
import com.wangzan101.mika.record.RunStore
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class R2ProbeTaskPrivacyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun persistedTaskSummaryRedactsSyntheticCredential() {
        val store = RunStore(tmp.root, { null }, 1, { 1L }, { null })
        val marker = "cfm_" + "X".repeat(32)
        val handle = store.open("测试备注 $marker")
        handle.close()
        val summary = store.summary(handle.runId)
        assertNotNull(summary)
        assertFalse("Confirmation-shaped text in the stored task summary",
            confirmationToken.containsMatchIn(checkNotNull(summary).goal))
    }
    @Test fun taskRecordAndConversationAreRedactedOnDiskAndOnReplay() {
        val marker = "cfm_" + "xY_9-xxx".repeat(4)
        val store = RunStore(tmp.root, { null }, 1, { 1L }, { null })
        val handle = store.open("测试备注")
        handle.event(RunEvent.TaskStarted(1, marker, "model"))
        handle.close()
        val events = File(tmp.root, "runs/${handle.runId}/events.jsonl")
        assertFalse(marker in events.readText())
        events.writeText(RunEvent.encode(RunEvent.TaskStarted(1, marker, "model")) + "\n")
        assertFalse(marker in (store.events(handle.runId).single() as RunEvent.TaskStarted).goal)
        val exported = tmp.newFolder("export")
        assertEquals(true, store.copyTo(handle.runId, exported))
        assertFalse(marker in File(exported, "events.jsonl").readText())

        val archive = tmp.newFolder("conversations")
        val conversations = ConversationStore(archive)
        conversations.append("new", Turn(marker, marker, "succeeded", steers = listOf(marker)))
        assertFalse(marker in File(archive, "new.json").readText())
        File(archive, "legacy.json").writeText("""[{"userText":"$marker","outcome":"$marker","status":"succeeded"}]""")
        assertFalse(marker in conversations.turns("legacy").single().userText)
        assertFalse(marker in ExportRedactor.apply(marker, RedactionLevel.Secrets))
    }
    @Test fun longTaskResultFilesUseTheSameCredentialRedaction() {
        val marker = "cfm_" + "Z9_-".repeat(8)
        val dirs = SandboxDirs(tmp.newFolder(), tmp.newFolder(), tmp.newFolder(), JVM_GATE, SandboxTree())
        val content = "结果".repeat(300) + marker
        val result = ConversationMcpResultStore(dirs, "conversation").save("superline", "tool", content)
        val file = File(dirs.workspace(WorkspaceKey.Conversation("conversation")), result.removePrefix("${SandboxPaths.WORKSPACE}/"))
        assertEquals("结果".repeat(300) + "[已隐藏]", file.readText())
    }
}
