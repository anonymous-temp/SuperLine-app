package com.superline.app.epoch

import android.content.Context
import android.util.Log
import com.wangzan101.mika.cap.sandbox.AndroidFdSys
import java.io.File
import kotlin.concurrent.thread

/** The content epoch on the phone: where it is kept and how old content is taken away. */
internal object ContentEpochStart {
    private const val TAG = "SuperLineEpoch"
    private const val PREFS = "superline-content"
    private const val KEY = "epoch"

    /**
     * Call from `Application.attachBaseContext`, with the base context: that is before the providers, before
     * `onCreate` and before any store exists. Later starts read one number and return.
     */
    fun run(context: Context) {
        val epoch = ContentEpoch(
            ContentDirs(
                files = context.filesDir, noBackup = context.noBackupFilesDir, cache = context.cacheDir,
                databases = context.getDatabasePath("remote-tasks.db").parentFile ?: File(context.filesDir.parentFile, "databases"),
                external = { runCatching { context.getExternalFilesDir(null) }.getOrNull() },
            ),
            record = PrefsRecord(context),
            preferences = Prefs(context),
            // By handle and without following links, as a deleted conversation's workspace is removed.
            deleteTree = { file -> file.parentFile?.let { AndroidFdSys.gate.deleteTree(it, file.name) } },
            log = { Log.w(TAG, it) },
        )
        try {
            epoch.run()?.let { Log.i(TAG, "content epoch ${it.from} -> ${ContentEpoch.CURRENT}: removed=${it.removed} failed=${it.failed}") }
        } catch (e: Exception) {
            // The epoch was not stored, so the next start repeats the removal.
            Log.e(TAG, "content epoch not applied", e)
        }
        if (epoch.hasTrash) thread(name = "content-epoch-purge", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            try {
                epoch.purge()
            } catch (e: Exception) {
                Log.w(TAG, "old content not fully deleted; the next start continues", e)
            }
        }
    }

    private class PrefsRecord(context: Context) : EpochRecord {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        override fun read(): Int? = if (prefs.contains(KEY)) prefs.getInt(KEY, 0) else null
        override fun write(epoch: Int) = check(prefs.edit().putInt(KEY, epoch).commit()) { "content epoch not saved" }
    }

    /** Through the same cached instances the stores use later, so none of them holds a stale copy. */
    private class Prefs(private val context: Context) : ContentPreferences {
        override fun clear(name: String): Boolean {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            if (prefs.all.isEmpty()) return false
            check(prefs.edit().clear().commit()) { "$name not cleared" }
            return true
        }

        override fun removeKeys(name: String, prefixes: List<String>): Int {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val keys = prefs.all.keys.filter { key -> prefixes.any(key::startsWith) }
            if (keys.isEmpty()) return 0
            val edit = prefs.edit()
            keys.forEach(edit::remove)
            check(edit.commit()) { "$name not updated" }
            return keys.size
        }
    }
}
