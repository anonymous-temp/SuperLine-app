package com.superline.app.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import com.wangzan101.mika.BuildConfig
import java.io.File

/**
 * superline: crash and ANR notes that the next launch sends with the feedback API, so a crash on someone's phone
 * reaches the operator with its stack trace. Two sources:
 * - the last uncaught Java exception, written by [install] before the process dies;
 * - the system's own exit records (crash, native crash, ANR) since the last send, which also covers a crash of
 *   an earlier version installed on the same phone.
 */
object CrashReports {
    private const val FILE = "last-crash.txt"
    private const val PREFS = "superline_crash_reports"
    private const val SEEN = "exit_seen_at"
    private const val TAG = "SuperlineCrash"
    /** The server keeps crash notes up to 12,000 characters. */
    const val LIMIT = 11_000
    private const val MAX_EXIT_RECORDS = 3
    private const val EXIT_WINDOW_MS = 7L * 24 * 3600 * 1000

    class Report(val text: String, val markSent: () -> Unit)

    private const val NONFATAL = "background-errors.txt"
    @Volatile private var appContext: Context? = null

    /**
     * For app-wide coroutine scopes: a failure in background work is logged and kept for the next report instead of
     * taking the whole app down (a coroutine without a handler crashes the process on Android).
     */
    fun handler(tag: String) = kotlinx.coroutines.CoroutineExceptionHandler { _, error ->
        Log.e(TAG, "background work failed in $tag", error)
        val app = appContext ?: return@CoroutineExceptionHandler
        runCatching {
            val file = File(app.filesDir, NONFATAL)
            if (file.length() < LIMIT) {
                file.appendText("--- $tag at ${java.time.Instant.now()}\n" + error.stackTraceToString().take(3_000) + "\n")
            }
        }
    }

    fun install(context: Context) {
        val app = context.applicationContext
        appContext = app
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                File(app.filesDir, FILE).writeText(
                    (header() + "process=${processName()} thread=${thread.name}\n" + error.stackTraceToString()).take(LIMIT),
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun header(): String =
        "app=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
            "android=${Build.VERSION.RELEASE} sdk ${Build.VERSION.SDK_INT}\n" +
            "device=${Build.MANUFACTURER} ${Build.MODEL}\n"

    private fun processName(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) android.app.Application.getProcessName() else "?"

    /** Reports that have not been sent yet, oldest first. Never throws. */
    fun pending(context: Context): List<Report> {
        val app = context.applicationContext
        val out = mutableListOf<Report>()
        runCatching { exitRecords(app, out) }.onFailure { Log.w(TAG, "exit records unreadable", it) }
        runCatching {
            val file = File(app.filesDir, FILE)
            if (file.isFile) out += Report("uncaught exception\n" + file.readText().take(LIMIT)) { file.delete() }
        }
        runCatching {
            val file = File(app.filesDir, NONFATAL)
            if (file.isFile) out += Report("background errors (the app kept running)\n" + header() + file.readText().take(LIMIT)) { file.delete() }
        }
        return out
    }

    private fun exitRecords(app: Context, out: MutableList<Report>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        val since = maxOf(seen, System.currentTimeMillis() - EXIT_WINDOW_MS)
        val am = app.getSystemService(ActivityManager::class.java) ?: return
        val wanted = setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)
        am.getHistoricalProcessExitReasons(null, 0, 20)
            .filter { it.reason in wanted && it.timestamp > since }
            .sortedBy { it.timestamp }
            .takeLast(MAX_EXIT_RECORDS)
            .forEach { info ->
                val kind = when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "crash"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                    else -> "ANR"
                }
                // ANR traces are text; a native tombstone is a binary protobuf, so only its description is sent.
                val trace = if (info.reason == ApplicationExitInfo.REASON_ANR) runCatching {
                    info.traceInputStream?.use { input -> readAtMost(input, LIMIT) }
                }.getOrNull() else null
                val text = "system exit record: $kind\n" +
                    "time=${java.time.Instant.ofEpochMilli(info.timestamp)} process=${info.processName} pid=${info.pid}\n" +
                    "description=${info.description ?: "-"} importance=${info.importance} pss=${info.pss}kB\n" +
                    (trace ?: "")
                out += Report(text.take(LIMIT)) {
                    if (info.timestamp > prefs.getLong(SEEN, 0L)) prefs.edit().putLong(SEEN, info.timestamp).apply()
                }
            }
    }

    private fun readAtMost(input: java.io.InputStream, limit: Int): String {
        val buffer = ByteArray(limit)
        var total = 0
        while (total < limit) {
            val n = input.read(buffer, total, limit - total)
            if (n < 0) break
            total += n
        }
        return String(buffer, 0, total, Charsets.UTF_8)
    }
}
