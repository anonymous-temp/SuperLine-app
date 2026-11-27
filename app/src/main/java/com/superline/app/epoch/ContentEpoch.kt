package com.superline.app.epoch

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** The app's storage roots; [external] is asked for only when something is removed. */
internal class ContentDirs(
    val files: File,
    val noBackup: File,
    val cache: File,
    val databases: File,
    val external: () -> File?,
)

/** Where the epoch itself is kept. */
internal interface EpochRecord {
    fun read(): Int?
    /** Durable before it returns. */
    fun write(epoch: Int)
}

/** The preference files that hold content beside settings. */
internal interface ContentPreferences {
    /** Empty the whole file [name]. True when it held anything. */
    fun clear(name: String): Boolean
    /** Remove the keys of [name] that start with one of [prefixes]; the rest of the file stays. Returns how many. */
    fun removeKeys(name: String, prefixes: List<String>): Int
}

/** One removal: the epoch found ([from], null when none was stored), entries taken away and entries that could not be. */
internal data class EpochRun(val from: Int?, val removed: Int, val failed: Int)

/**
 * The content epoch: a small number in the app's own preferences. A build that raises [CURRENT] starts without the
 * chats, tasks, conversations, run records and attachments that earlier builds wrote, as a first install does;
 * settings, provisioning, phone control, skills, knowledge and memory are not touched.
 *
 * [run] must be the first code of the process that looks at storage: every store reads its files when it is first
 * opened, so what is gone by then was never seen. A directory is renamed into [trash] in one step and its contents
 * are deleted afterwards by [purge]; the epoch is written last. A process that dies in between finds the old epoch
 * and runs again, over paths that are already empty.
 */
internal class ContentEpoch(
    private val dirs: ContentDirs,
    private val record: EpochRecord,
    private val preferences: ContentPreferences,
    /** Deletes a file, a link or a whole directory without following links. */
    private val deleteTree: (File) -> Unit,
    private val current: Int = CURRENT,
    private val log: (String) -> Unit = {},
) {
    private val trash = File(dirs.files, TRASH)

    /** Null when the stored epoch is already [current]: nothing is looked at beyond the number. */
    fun run(): EpochRun? {
        val stored = record.read()
        if (stored != null && stored >= current) return null
        var removed = 0
        var failed = 0
        for (entry in content()) {
            when (remove(entry)) {
                true -> removed++
                false -> failed++
                null -> Unit
            }
        }
        for (name in PREFERENCE_FILES) {
            try { if (preferences.clear(name)) removed++ } catch (e: Exception) { failed++; log("preferences $name: $e") }
        }
        for ((name, prefixes) in PREFERENCE_KEYS) {
            try { removed += preferences.removeKeys(name, prefixes) } catch (e: Exception) { failed++; log("preferences $name: $e") }
        }
        // Last: until this is stored, a restart repeats the removal.
        record.write(current)
        return EpochRun(stored, removed, failed)
    }

    val hasTrash: Boolean get() = present(trash)

    /** Delete what [run] moved aside, now or in an earlier process. Slow for a large workspace; keep it off the main thread. */
    fun purge() {
        if (hasTrash) deleteTree(trash)
    }

    /** True: taken away. False: still there. Null: there was nothing. */
    private fun remove(entry: File): Boolean? {
        if (!present(entry)) return null
        if (moveAside(entry)) return true
        // Another volume, or a rename the file system refused: delete it where it is.
        return try {
            deleteTree(entry)
            !present(entry)
        } catch (e: Exception) {
            log("${entry.name}: $e")
            false
        }
    }

    private fun moveAside(entry: File): Boolean {
        if (!trash.isDirectory && !trash.mkdirs()) return false
        var target = File(trash, entry.name)
        var n = 1
        while (present(target)) target = File(trash, "${entry.name}.${n++}")
        return entry.renameTo(target)
    }

    /** Every file and directory that holds content, existing or not. */
    private fun content(): List<File> = buildList {
        // The two personal chats (medical and non-medical): messages, task cards, summary, greeting marker, turn
        // outbox, inbox journal with its cursor and follow-ups; and the screen recordings of their tasks.
        // `personal/apps` and `personal/sites` are the user's notes about apps and sites: they stay.
        val personal = File(dirs.files, "personal")
        addAll(family(personal, "main-v1.json"))
        addAll(family(personal, "native-v1.json"))
        // The patient's other conversations with superline and the list that names them.
        addAll(personal.listFiles { f -> f.name.startsWith("xiaoyin-") }.orEmpty().sortedBy { it.name })
        add(File(personal, "replays"))
        // Every conversation of the drawer with its title, pin, archive and branch marks, and the open-chat pointer.
        add(File(dirs.files, "conversations"))
        // Run records (summary, events, screens) and the per-run figures, which carry each task's goal.
        add(File(dirs.files, "runs"))
        addAll(family(dirs.files, "run-metrics.jsonl"))
        // The ledgers a restart reads to resume, report or deliver earlier work: runs, child runs, deliveries,
        // queued follow-ups, and schedules with their fire windows (each is bound to a conversation).
        for (name in LEDGERS) addAll(family(dirs.files, name))
        // Unsent shared drafts, attachments picked from the file library, and every conversation's workspace
        // (attachments, screens the user sent, downloads, files tasks wrote).
        add(File(dirs.files, "shared-drafts"))
        // Summaries of earlier tasks (goal, conclusion, steps) are earlier content too.
        add(File(dirs.files, "task_memory"))
        add(File(dirs.files, "library-attachments"))
        add(File(dirs.files, "sandbox/work"))
        // Detailed traces of runs.
        add(File(dirs.noBackup, "harness-traces"))
        // Tasks started from a computer: their index points at conversations and run records.
        addAll(family(dirs.databases, "remote-tasks.db", separator = "-"))
        // Copies of attachments and exports made for viewing, sending or uploading.
        for (name in CACHES) add(File(dirs.cache, name))
        addAll(dirs.cache.listFiles { f -> f.name.startsWith("lab-") && f.name.endsWith(".upload") }.orEmpty().sortedBy { it.name })
        // The copy of run records a developer option mirrors to external storage.
        dirs.external()?.let { add(File(it, "runs")) }
    }

    /** [name] and what its store writes beside it: `.tmp`, `.bak`, `.new`, `.corrupt…`, `.conditions`, `-wal`. */
    private fun family(dir: File, name: String, separator: String = "."): List<File> =
        dir.listFiles { f -> f.name == name || f.name.startsWith(name + separator) }.orEmpty().sortedBy { it.name }

    private fun present(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    companion object {
        /** Raise by one in the build that should start without earlier content. */
        const val CURRENT = 16

        /** Under the files directory, so a rename from the other roots of internal storage stays on one volume. */
        const val TRASH = "content-epoch-trash"

        val LEDGERS = listOf("runs-v3.json", "children-v3.json", "outbox-v3.json", "followups-v1.json", "triggers-v3.json")
        val CACHES = listOf("attach", "library-viewing", "exports", "remote-uploads", "wechat-images")

        /** Files imported from the phone into a conversation's workspace, listed by conversation. */
        val PREFERENCE_FILES = listOf("device_imports")

        /**
         * Journals keyed by server-side ids, which a reset server gives out again: confirmations in flight and
         * declined proposals, lab declines waiting to be sent, and the reminders already armed on this phone.
         * The provisioning record, the medical-layer switch and the prompt markers share this file and stay.
         */
        val PREFERENCE_KEYS = mapOf("superline-installation" to listOf("confirm.", "labs.declines.", "sl-reminder-"))
    }
}
