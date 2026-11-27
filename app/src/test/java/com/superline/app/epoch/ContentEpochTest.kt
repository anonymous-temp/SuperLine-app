package com.superline.app.epoch

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.chat.SharedDraft
import com.wangzan101.mika.chat.SharedDraftStore
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.run.ChildPhase
import com.wangzan101.mika.core.run.ChildRecord
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunMetrics
import com.wangzan101.mika.core.run.record.RunSummary
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.DeliveryRecord
import com.wangzan101.mika.core.run.DeliveryState
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunPhase
import com.wangzan101.mika.core.run.StoredRun
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.workspace.NioFdSys
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import com.wangzan101.mika.personal.PersonalReplayStore
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.task.FileChildRunStore
import com.wangzan101.mika.task.FileFollowUpQueueStore
import com.wangzan101.mika.task.FileOutboxStore
import com.wangzan101.mika.task.FileRunStateStore
import com.wangzan101.mika.task.FileTriggerStore
import com.wangzan101.mika.task.FollowUpQueue
import com.wangzan101.mika.task.QueuedFollowUp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

class ContentEpochTest {
    @get:Rule val tmp = TemporaryFolder()

    private val files get() = File(tmp.root, "data/files")
    private val noBackup get() = File(tmp.root, "data/no_backup")
    private val cache get() = File(tmp.root, "data/cache")
    private val databases get() = File(tmp.root, "data/databases")
    private val external get() = File(tmp.root, "external/files")
    private val gate = WorkspaceFileGate(NioFdSys)

    private class Record(var value: Int?) : EpochRecord {
        var reads = 0
        var failure: Throwable? = null
        override fun read(): Int? { reads++; return value }
        override fun write(epoch: Int) {
            failure?.let { failure = null; throw it }
            value = epoch
        }
    }

    private class Prefs(vararg files: Pair<String, Map<String, Any>>) : ContentPreferences {
        val stored = files.associate { it.first to it.second.toMutableMap() }.toMutableMap()
        var calls = 0
        var failure: Throwable? = null
        override fun clear(name: String): Boolean {
            calls++
            failure?.let { failure = null; throw it }
            val file = stored[name]?.takeIf { it.isNotEmpty() } ?: return false
            file.clear()
            return true
        }
        override fun removeKeys(name: String, prefixes: List<String>): Int {
            calls++
            val file = stored[name] ?: return 0
            val keys = file.keys.filter { key -> prefixes.any(key::startsWith) }
            keys.forEach(file::remove)
            return keys.size
        }
    }

    /** Stands for the process dying: nothing in the removal catches it. */
    private class Died : Error("process died")

    private fun epoch(
        record: Record,
        prefs: Prefs = Prefs(),
        current: Int = ContentEpoch.CURRENT,
        deleteTree: (File) -> Unit = { gate.deleteTree(it.parentFile, it.name) },
    ) = ContentEpoch(ContentDirs(files, noBackup, cache, databases) { external }, record, prefs, deleteTree, current)

    private fun write(root: File, path: String, text: String = path): File =
        File(root, path).apply { parentFile.mkdirs(); writeText(text) }

    /** Every kind of content earlier builds left behind, as the stores name their files. */
    private fun oldContent(): List<File> = listOf(
        write(files, "personal/main-v1.json"), write(files, "personal/main-v1.json.bak"), write(files, "personal/main-v1.json.new"),
        write(files, "personal/main-v1.json.unreadable-1700000000000"), write(files, "personal/native-v1.json"),
        write(files, "personal/replays/task-1/1700000000000.jpg"),
        write(files, "conversations/c1.json"), write(files, "conversations/c1.title"), write(files, "conversations/current"),
        write(files, "runs/20261120-101010-abc123/run.json"), write(files, "runs/20261120-101010-abc123/events.jsonl"),
        write(files, "runs/20261120-101010-abc123/screens/0001.jpg"),
        write(files, "run-metrics.jsonl"), write(files, "run-metrics.jsonl.tmp"),
        write(files, "runs-v3.json"), write(files, "runs-v3.json.corrupt"), write(files, "runs-v3.json.tmp"),
        write(files, "children-v3.json"), write(files, "outbox-v3.json"),
        write(files, "followups-v1.json"), write(files, "followups-v1.json.corrupt-1700000000000"),
        write(files, "triggers-v3.json"), write(files, "triggers-v3.json.conditions"),
        write(files, "shared-drafts/draft.json"), write(files, "shared-drafts/one.jpg"),
        write(files, "task_memory/task_memory.bin"),
        write(files, "library-attachments/report.pdf"),
        write(files, "sandbox/work/c-c1/attachments/photo.jpg"), write(files, "sandbox/work/c-c1/downloads/a.csv"),
        write(noBackup, "harness-traces/20261120-101010-abc123/trace.pb"),
        write(databases, "remote-tasks.db"), write(databases, "remote-tasks.db-journal"),
        write(databases, "remote-tasks.db-wal"), write(databases, "remote-tasks.db-shm"),
        write(cache, "attach/camera/p.jpg"), write(cache, "attach/viewing/v.png"), write(cache, "library-viewing/x.pdf"),
        write(cache, "exports/e.pdf"), write(cache, "remote-uploads/u.bin"), write(cache, "wechat-images/w.jpg"),
        write(cache, "lab-123.upload"),
        write(external, "runs/20261120-101010-abc123/run.json"),
    )

    /** What the brief keeps: settings, provisioning, phone control, skills, knowledge, memory, counters. */
    private fun keptFiles(): List<File> = listOf(
        write(files, "settings/providers.json"), write(files, "settings/provider-keys.json"),
        write(files, "settings/mcp-servers.json"), write(files, "settings/mcp-server-secrets.bin"),
        write(files, "usage-v1.json"), write(files, "approvals.json"), write(files, "app-access.json"),
        write(files, "memory_settings.json"), write(files, "sandbox-settings.json"), write(files, "update-v1.json"),
        write(files, "recommended-tasks-v2.json"),
        write(files, "memory/memory.bin"), write(files, "memory/profile.bin"),
        write(files, "skills/order-food/SKILL.md"), write(files, "knowledge/apps/wechat/meta.json"),
        write(files, "personal/apps/wechat/NOTES.md"), write(files, "personal/sites/zhihu.com/NOTES.md"),
        write(files, "routes/r1.json"), write(files, "teach/session.json"), write(files, "plugins/registry.json"),
        write(files, "sandbox/rootfs/bin/sh"), write(files, "sandbox/skills/documents/SKILL.md"), write(files, "sandbox/state.json"),
        write(files, "web/sites.json"), write(files, "wechat/state.json"), write(files, "proactive/topics.bin"),
        write(files, "call-history-v2.enc"), write(files, "skin/background.webp"),
        write(noBackup, "adb/adbkey.bin"), write(noBackup, "ocr-guard/state"),
        write(databases, "webview.db"),
        write(cache, "proot-tmp/t"), write(cache, "lab-notes.txt"),
        write(external, "Download/updates/app.apk"), write(external, "mcp-usb.json"),
    )

    private fun oldPrefs() = Prefs(
        "device_imports" to mapOf("records" to """{"schemaVersion":1,"records":[]}"""),
        "superline-installation" to mapOf(
            "record" to "{bootstrap}", "medical_layer_enabled" to true, "inbox_permission_requested" to true,
            "phone_prompt_seen" to true,
            "confirm.owner1.proposal:7" to "request-7", "confirm.owner1.proposal:8.declined" to true,
            "labs.declines.owner1" to "{}", "sl-reminder-owner1-3" to true,
        ),
        "feature_flags" to mapOf("personal_start" to true, "theme_mode" to "dark"),
        "speech" to mapOf("choice" to "company"),
    )

    private val keptInstallationKeys = setOf("record", "medical_layer_enabled", "inbox_permission_requested", "phone_prompt_seen")

    private fun present(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun snapshot(kept: List<File>) = kept.associateWith { it.readText() }

    @Test fun oldContentIsGoneSettingsStayAndTheEpochIsStored() {
        val content = oldContent()
        val kept = snapshot(keptFiles())
        val prefs = oldPrefs()
        val record = Record(null)
        val epoch = epoch(record, prefs)

        val run = epoch.run()

        assertEquals(ContentEpoch.CURRENT, record.value)
        assertEquals(null, run?.from)
        assertEquals(0, run?.failed)
        assertTrue("something was removed", run!!.removed > 0)
        content.forEach { assertFalse("old content is still there: $it", present(it)) }
        for (dir in listOf("conversations", "runs", "shared-drafts", "library-attachments", "sandbox/work", "personal/replays")) {
            assertFalse("old directory is still there: $dir", present(File(files, dir)))
        }
        kept.forEach { (file, text) -> assertEquals("kept file changed: $file", text, file.takeIf { it.isFile }?.readText()) }
        assertTrue(prefs.stored.getValue("device_imports").isEmpty())
        assertEquals(keptInstallationKeys, prefs.stored.getValue("superline-installation").keys)
        assertEquals(mapOf("personal_start" to true, "theme_mode" to "dark"), prefs.stored.getValue("feature_flags"))
        assertEquals(mapOf("choice" to "company"), prefs.stored.getValue("speech"))

        // What was moved aside is deleted afterwards, and only that.
        assertTrue(epoch.hasTrash)
        epoch.purge()
        assertFalse(epoch.hasTrash)
        assertFalse(present(File(files, ContentEpoch.TRASH)))
        kept.forEach { (file, text) -> assertEquals("kept file changed by the purge: $file", text, file.takeIf { it.isFile }?.readText()) }
    }

    @Test fun aLaterStartReadsTheEpochAndTouchesNothing() {
        oldContent()
        val prefs = oldPrefs()
        val record = Record(null)
        epoch(record, prefs).let { it.run(); it.purge() }
        // What the person writes after the clean start.
        val fresh = listOf(
            write(files, "personal/main-v1.json", "new chat"), write(files, "conversations/n1.json", "new conversation"),
            write(files, "runs/20261125-090000-new001/run.json", "new run"), write(files, "runs-v3.json", "[]"),
            write(files, "sandbox/work/c-n1/attachments/new.jpg", "new attachment"), write(files, "triggers-v3.json", "new plan"),
        )
        prefs.stored.getValue("superline-installation")["confirm.owner1.proposal:1"] = "request-1"
        prefs.stored.getValue("device_imports")["records"] = "new import"
        val calls = prefs.calls
        val reads = record.reads

        val again = epoch(record, prefs)
        assertNull(again.run())

        assertEquals(reads + 1, record.reads)
        assertEquals(calls, prefs.calls)
        assertEquals(ContentEpoch.CURRENT, record.value)
        fresh.forEach { assertTrue("new content was removed: $it", it.isFile) }
        assertEquals("request-1", prefs.stored.getValue("superline-installation")["confirm.owner1.proposal:1"])
        assertEquals("new import", prefs.stored.getValue("device_imports")["records"])
        assertFalse(again.hasTrash)
    }

    @Test fun aFreshInstallationStoresTheEpochAndRemovesNothing() {
        listOf(files, noBackup, cache).forEach { it.mkdirs() }
        val prefs = Prefs()
        val record = Record(null)
        val epoch = epoch(record, prefs)

        assertEquals(EpochRun(from = null, removed = 0, failed = 0), epoch.run())

        assertEquals(ContentEpoch.CURRENT, record.value)
        assertFalse(epoch.hasTrash)
        assertEquals(emptyList<String>(), files.list().orEmpty().toList())
        assertEquals(emptyList<String>(), cache.list().orEmpty().toList())
        assertEquals(emptyList<String>(), noBackup.list().orEmpty().toList())
        assertFalse(databases.exists())
        assertTrue(prefs.stored.values.all { it.isEmpty() })
    }

    @Test fun anOlderEpochIsRaisedAndANewerOneIsLeftAlone() {
        val content = oldContent()
        val older = Record(ContentEpoch.CURRENT - 1)
        assertEquals(ContentEpoch.CURRENT - 1, epoch(older).run()?.from)
        assertEquals(ContentEpoch.CURRENT, older.value)
        content.forEach { assertFalse(present(it)) }

        val again = oldContent()
        val newer = Record(ContentEpoch.CURRENT + 1)
        assertNull(epoch(newer).run())
        assertEquals(ContentEpoch.CURRENT + 1, newer.value)
        again.forEach { assertTrue(it.isFile) }
    }

    @Test fun dyingBeforeTheEpochIsStoredRepeatsTheRemovalHarmlessly() {
        val content = oldContent()
        val kept = snapshot(keptFiles())
        val prefs = oldPrefs()
        val record = Record(14).apply { failure = Died() }

        assertThrows(Died::class.java) { epoch(record, prefs).run() }
        assertEquals("the epoch is written last", 14, record.value)
        content.forEach { assertFalse(present(it)) }

        // The next process: nothing is left at the old paths, and the half-deleted trash of the first is still there.
        val next = epoch(record, prefs)
        assertEquals(EpochRun(from = 14, removed = 0, failed = 0), next.run())
        assertEquals(ContentEpoch.CURRENT, record.value)
        next.purge()
        assertFalse(next.hasTrash)
        kept.forEach { (file, text) -> assertEquals(text, file.takeIf { it.isFile }?.readText()) }
        assertEquals(keptInstallationKeys, prefs.stored.getValue("superline-installation").keys)
    }

    @Test fun dyingMidwayFinishesOnTheNextStart() {
        val content = oldContent()
        val kept = snapshot(keptFiles())
        val prefs = oldPrefs().apply { failure = Died() }
        val record = Record(null)

        // Files are out of the way; the process dies before the preferences are done and the epoch is stored.
        assertThrows(Died::class.java) { epoch(record, prefs).run() }
        assertNull(record.value)
        assertTrue(prefs.stored.getValue("superline-installation").containsKey("confirm.owner1.proposal:7"))
        // The same directory names can appear again before the next start finishes the job.
        val late = write(files, "conversations/c1.json", "written by the dying process")

        val next = epoch(record, prefs)
        val run = next.run()
        assertEquals(0, run?.failed)
        assertEquals(ContentEpoch.CURRENT, record.value)
        (content + late).forEach { assertFalse(present(it)) }
        assertTrue(prefs.stored.getValue("device_imports").isEmpty())
        assertEquals(keptInstallationKeys, prefs.stored.getValue("superline-installation").keys)
        next.purge()
        assertFalse(next.hasTrash)
        kept.forEach { (file, text) -> assertEquals(text, file.takeIf { it.isFile }?.readText()) }
    }

    @Test fun contentThatCannotBeMovedAsideIsDeletedInPlace() {
        val content = oldContent()
        val kept = snapshot(keptFiles())
        // No directory can be made here, so every rename fails, as it does across volumes.
        write(files, ContentEpoch.TRASH, "in the way")
        val record = Record(null)
        val epoch = epoch(record)

        val run = epoch.run()

        assertEquals(0, run?.failed)
        assertEquals(ContentEpoch.CURRENT, record.value)
        content.forEach { assertFalse(present(it)) }
        epoch.purge()
        assertFalse(epoch.hasTrash)
        kept.forEach { (file, text) -> assertEquals(text, file.takeIf { it.isFile }?.readText()) }
    }

    @Test fun anEntryThatCannotBeDeletedIsCountedAndTheEpochIsStillStored() {
        oldContent()
        write(files, ContentEpoch.TRASH, "in the way")
        val record = Record(null)
        val stubborn = File(files, "conversations")
        val epoch = epoch(record, deleteTree = { file ->
            if (file == stubborn) throw IOException("busy")
            gate.deleteTree(file.parentFile, file.name)
        })

        val run = epoch.run()

        // Never a second removal over what the person writes next: the epoch is stored whatever could not be deleted.
        assertEquals(1, run?.failed)
        assertEquals(ContentEpoch.CURRENT, record.value)
        assertTrue(stubborn.isDirectory)
        assertFalse(present(File(files, "runs")))
        assertNull(epoch(record).run())
    }

    @Test fun aLinkInsideAWorkspaceIsRemovedWithoutTouchingWhatItPointsAt() {
        val kept = snapshot(keptFiles())
        val workspace = File(files, "sandbox/work/c-c1").apply { mkdirs() }
        Files.createSymbolicLink(File(workspace, "settings").toPath(), File(files, "settings").toPath())
        Files.createSymbolicLink(File(workspace, "memory.bin").toPath(), File(files, "memory/memory.bin").toPath())
        val record = Record(null)
        val epoch = epoch(record)

        epoch.run()
        epoch.purge()

        assertFalse(present(workspace))
        assertFalse(epoch.hasTrash)
        kept.forEach { (file, text) -> assertEquals(text, file.takeIf { it.isFile }?.readText()) }
    }

    @Test fun everyStoreOpensEmptyAfterTheRemoval() {
        val id = "20261120-101010-abc123"
        fun conversations() = ConversationStore(File(files, "conversations"))
        fun runRecords() = RunStore(files, { external }, 30, { 1_760_000_000_000L }, { it })
        fun replays() = PersonalReplayStore(File(files, "personal/replays"))
        fun drafts() = SharedDraftStore(File(files, "shared-drafts"))
        fun runs() = FileRunStateStore(File(files, "runs-v3.json"))
        fun children() = FileChildRunStore(File(files, "children-v3.json"))
        fun outbox() = FileOutboxStore(File(files, "outbox-v3.json"))
        fun followUps() = FollowUpQueue(FileFollowUpQueueStore(File(files, "followups-v1.json")))
        fun triggers() = FileTriggerStore(File(files, "triggers-v3.json"))

        // Written through the stores themselves, as an earlier build did.
        conversations().let {
            it.append("c1", Turn("查一下明天的号", "已经查到", "succeeded", runId = id))
            it.setTitle("c1", "查号")
            it.setPinned("c1", true)
            it.setCurrent(CurrentChat.Open("c1"))
        }
        File(files, "runs/$id").mkdirs()
        File(files, "runs/$id/run.json").writeText(RunEvent.json.encodeToString(RunSummary.serializer(), RunSummary(id = id, goal = "查号", startedAtMs = 1)))
        runRecords().metrics.append(RunMetrics(runId = id, goal = "查号"))
        replays().let { it.begin("c1"); assertTrue(it.append("c1", ByteArray(8))); it.end("c1") }
        assertTrue(drafts().save(SharedDraft("c2", "https://example.com")))
        runs().save(StoredRun(RunId("run-1"), "c1", "查号", RunPhase.Aftercare, recordId = id))
        children().save(ChildRecord("child-1", "run-1", ChildPhase.Running, atMs = 1))
        outbox().save(DeliveryRecord(ChannelPeer("local", "owner", "c1"), Delivery.Notice("notice-1", "c1", "任务中断了"), DeliveryState.Delivered))
        assertTrue(followUps().add(QueuedFollowUp("f1", "c1", "再查后天的")))
        triggers().upsert(TriggerDefinition(id = "plan-1", threadId = "c1", goal = "每天提醒吃药", nextAtMs = 2_000_000_000_000L, intervalMs = 86_400_000L))
        write(files, "personal/main-v1.json", """{"messages":[{"id":"m1","role":"user","text":"你好","at":1}]}""")
        write(files, "personal/main-v1.json.bak", "{}")
        write(files, "personal/native-v1.json", "{}")

        assertEquals(listOf("c1"), conversations().list().map { it.id })
        assertEquals(listOf(id), runRecords().list().map { it.id })
        assertEquals(1, runRecords().metrics.all().size)
        assertEquals(1, replays().frames("c1").size)
        assertEquals("c2", drafts().read()?.conversationId)
        assertEquals(1, runs().all().size)
        assertEquals(1, children().all().size)
        assertEquals(1, outbox().all().size)
        assertEquals(1, followUps().changes.value.size)
        assertEquals(1, triggers().all().size)

        val record = Record(14)
        val epoch = epoch(record)
        assertEquals(0, epoch.run()?.failed)
        epoch.purge()

        conversations().let {
            assertTrue(it.list(includeArchived = true).isEmpty())
            assertTrue(it.turns("c1").isEmpty())
            assertNull(it.title("c1"))
            assertNull(it.currentChat())
        }
        assertTrue(runRecords().list().isEmpty())
        assertNull(runRecords().summary(id))
        assertTrue(runRecords().metrics.all().isEmpty())
        assertTrue(replays().frames("c1").isEmpty())
        assertNull(drafts().read())
        // Nothing for the restart paths to find: no run to mark interrupted, no delivery to repeat, no queued
        // follow-up to start, no schedule to fire into a conversation that is gone.
        assertTrue(runs().all().isEmpty())
        assertTrue(runs().interruptUnfinished().isEmpty())
        assertTrue(children().all().isEmpty())
        assertTrue(outbox().all().isEmpty())
        assertTrue(followUps().changes.value.isEmpty())
        assertTrue(triggers().all().isEmpty())
        assertTrue(triggers().windows().isEmpty())
        // The personal store starts from an empty state exactly when neither its file nor its backup exists.
        for (name in listOf("main-v1.json", "native-v1.json")) {
            assertFalse(present(File(files, "personal/$name")))
            assertFalse(present(File(files, "personal/$name.bak")))
        }
    }
}
