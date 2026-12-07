package com.superline.app.bootstrap

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Erasing this app's data after a log-out without leaving the app. `ActivityManager.clearApplicationUserData` does the
 * same erasing but force-stops the app, which drops the person on the phone's home screen and switches the accessibility
 * service off. Here the log-out leaves a marker, the app restarts itself, and the next process moves every private file
 * aside before anything has opened one ([run] is called from `Application.attachBaseContext`).
 */
internal class LocalReset(
    private val dataDir: File,
    /** The app's directories on shared storage, emptied with the private ones. */
    private val external: () -> List<File>,
    /** Deletes a file, a link or a whole directory without following links. */
    private val deleteTree: (File) -> Unit,
) {
    private val marker = File(dataDir, MARKER)
    private val trash = File(dataDir, TRASH)

    val hasTrash: Boolean get() = present(trash)

    /** Ask for the reset; durable before it returns. */
    fun request() {
        marker.createNewFile()
        check(marker.isFile) { "reset not recorded" }
    }

    /**
     * True when a reset was pending and the data was moved aside. The marker goes only after every entry has moved or
     * been deleted, so a process that dies halfway, or an entry that stays, is tried again at the next start.
     */
    fun run(): Boolean {
        if (!marker.isFile) return false
        if (!trash.isDirectory) check(trash.mkdirs()) { "no trash directory" }
        var left = 0
        for (entry in dataDir.listFiles().orEmpty()) {
            if (entry.name in KEPT) continue
            var target = File(trash, entry.name)
            var n = 1
            while (present(target)) target = File(trash, "${entry.name}.${n++}")
            if (!entry.renameTo(target)) deleteTree(entry)
            if (present(entry)) left++
        }
        for (dir in external()) dir.listFiles().orEmpty().forEach(deleteTree)
        if (left == 0) marker.delete()
        return true
    }

    /** Delete what [run] moved aside, now or in an earlier process. Slow; keep it off the main thread. */
    fun purge() {
        if (hasTrash) deleteTree(trash)
    }

    private fun present(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    companion object {
        const val MARKER = "superline-reset"
        const val TRASH = "superline-reset-trash"

        /** `lib` belongs to the system (the installed native libraries). */
        private val KEPT = setOf("lib", MARKER, TRASH)
    }
}
