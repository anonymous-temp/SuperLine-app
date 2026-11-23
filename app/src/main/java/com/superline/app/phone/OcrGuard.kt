package com.superline.app.phone

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Text recognition is switched off on this device; a screen read reports it as unavailable. */
class OcrUnavailableException(reason: String) : IllegalStateException("text recognition is switched off: $reason")

/**
 * FX6C: Keeps on-device text recognition (ML Kit, native code running in this process) from taking the whole app down.
 *
 * A native abort inside the recognizer cannot be caught: it kills the process, and with it the chat and every running
 * task (r12rc2 walk: SIGABRT in `vkp-mediapipe-1`, `ndk_translation ... Arm64WriteToFpcr`, four times in one hour).
 * Moving recognition into its own process would contain it, but ML Kit initialises only in the main process and a
 * full-screen bitmap does not fit through binder, so that change is large and could not be proven on a device here.
 * Instead recognition is not offered where it is known to abort:
 * 1. Under ABI translation (an arm64 install on an x86 device, as on the lab's redroid) its arm64 code aborts in the
 *    translation layer, so it is off from the start.
 * 2. Anywhere else, a marker file holds the recognizing process id while recognition runs. When a later start finds
 *    the marker of a process that is gone, and the system says that process died of a native crash (or cannot say,
 *    before Android 11), recognition stays off for this app version. One crash at most, never a crash loop.
 * Screens without a readable accessibility tree are then read as unavailable, and the task hands over to the user.
 */
object OcrGuard {
    private const val TAG = "OcrGuard"
    @Volatile private var gate: OcrGate? = null

    fun install(context: Context) {
        val app = context.applicationContext
        gate = OcrGate(
            dir = File(app.noBackupFilesDir, "ocr-guard"),
            version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode }.getOrDefault(0L),
            translated = translatedAbi(Build.SUPPORTED_ABIS.firstOrNull(), app.applicationInfo.nativeLibraryDir),
            pid = Process.myPid(),
            alive = { pid -> File("/proc/$pid").exists() },
            diedNatively = { pid -> nativeCrash(app, pid) },
        ).start().also { if (!it.allowed) Log.w(TAG, "text recognition off: ${it.reason}") }
    }

    val allowed: Boolean get() = gate?.allowed ?: true
    val reason: String? get() = gate?.reason

    /** Call before recognition starts; false means it must not run. Every true is matched by one [end]. */
    fun begin(): Boolean = gate?.begin() ?: true
    fun end() { gate?.end() }

    /** An arm build whose native code runs through translation on an x86 device. */
    fun translatedAbi(primaryAbi: String?, nativeLibraryDir: String?): Boolean {
        val installed = nativeLibraryDir?.trimEnd('/')?.substringAfterLast('/') ?: return false
        return primaryAbi?.startsWith("x86") == true && installed.startsWith("arm")
    }

    private fun nativeCrash(context: Context, pid: Int): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        val exit = runCatching { manager.getHistoricalProcessExitReasons(context.packageName, pid, 1).firstOrNull() }.getOrNull()
            ?: return null
        return exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
    }
}

/** The file-backed decision behind [OcrGuard]; kept free of Android types so it can be tested on the JVM. */
internal class OcrGate(
    private val dir: File,
    private val version: Long,
    private val translated: Boolean,
    private val pid: Int,
    private val alive: (Int) -> Boolean,
    private val diedNatively: (Int) -> Boolean?,
) {
    private val marker = File(dir, "recognizing")
    private val off = File(dir, "off-$version")
    private val active = AtomicInteger()
    @Volatile var reason: String? = null
        private set
    val allowed: Boolean get() = reason == null

    fun start(): OcrGate {
        runCatching { dir.mkdirs() }
        val previous = runCatching { marker.readText().trim().toInt() }.getOrNull()
        if (previous != null && previous != pid && !alive(previous)) {
            // The process that was recognizing is gone. Only a native crash (or an unknown cause) turns recognition off.
            if (diedNatively(previous) != false) runCatching { off.writeText("process $previous died while recognizing text") }
            runCatching { marker.delete() }
        }
        reason = when {
            translated -> "translated"
            off.exists() -> "crashed"
            else -> null
        }
        return this
    }

    @Synchronized fun begin(): Boolean {
        if (!allowed) return false
        if (active.getAndIncrement() == 0) runCatching { marker.writeText(pid.toString()) }
        return true
    }

    @Synchronized fun end() {
        if (active.decrementAndGet() <= 0) {
            active.set(0)
            runCatching { marker.delete() }
        }
    }
}
