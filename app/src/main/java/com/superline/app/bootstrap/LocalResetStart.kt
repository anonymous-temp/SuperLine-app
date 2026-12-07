package com.superline.app.bootstrap

import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import com.wangzan101.mika.cap.sandbox.AndroidFdSys
import com.wangzan101.mika.task.TriggerRuntime
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** [LocalReset] on the phone. */
internal object LocalResetStart {
    private const val TAG = "SuperLineReset"

    private fun reset(context: Context) = LocalReset(
        dataDir = context.dataDir,
        external = { runCatching { listOfNotNull(context.getExternalFilesDir(null), context.externalCacheDir) }.getOrDefault(emptyList()) },
        deleteTree = { file -> file.parentFile?.let { AndroidFdSys.gate.deleteTree(it, file.name) } },
    )

    /** Call from `Application.attachBaseContext`, before any store exists. */
    fun run(context: Context) {
        val reset = reset(context)
        try {
            if (reset.run()) Log.i(TAG, "local data cleared after a log-out")
        } catch (e: Exception) {
            // The marker is still there, so the next start tries again.
            Log.e(TAG, "local data not cleared", e)
        }
        if (reset.hasTrash) thread(name = "local-reset-purge", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            try { reset.purge() } catch (e: Exception) { Log.w(TAG, "old data not fully deleted; the next start continues", e) }
        }
    }

    /**
     * Record the reset, take back what the system holds for this account (schedules, jobs, notifications) and start the
     * app again from its first screen. Does not return.
     */
    fun restart(context: Context) {
        val app = context.applicationContext
        reset(app).request()
        runCatching { TriggerRuntime.suspendAlarms(app) }
        runCatching { app.getSystemService(JobScheduler::class.java).cancelAll() }
        runCatching { app.getSystemService(NotificationManager::class.java).cancelAll() }
        runCatching { app.stopService(Intent(app, com.superline.app.inbox.InboxService::class.java)) }
        val launcher = checkNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName)?.component)
        app.startActivity(Intent.makeRestartActivityTask(launcher))
        Process.killProcess(Process.myPid())
        exitProcess(0)
    }
}
