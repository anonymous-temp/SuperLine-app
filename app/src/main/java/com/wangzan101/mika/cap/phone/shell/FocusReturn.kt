package com.wangzan101.mika.cap.phone.shell

import android.annotation.SuppressLint
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.Display
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * superline: gives the system's top input focus back to the main screen after SuperLine acted on its virtual display.
 *
 * A virtual display without its own focus (untrusted, which some ROMs force, or any display before Android 14) becomes
 * the top focused display whenever something is injected into it or an app starts a page on it: the window manager
 * moves the touched display to the top (WindowManagerService.moveDisplayToTopInternal; only FLAG_OWN_FOCUS together
 * with FLAG_STEAL_TOP_FOCUS_DISABLED, Android 14+ and trusted, prevents it). From then on the person's Back gesture
 * and keys go to the app on the virtual display, not to the screen they are looking at. No injection flag avoids
 * this: InputDispatcher.dispatchPointerDownOutsideFocus fires for every pointer-class DOWN, and a non-pointer source
 * would be routed to the focused window instead of the touched spot.
 *
 * So after a burst of input the top focus is handed back to the main screen's top task once the display has been
 * quiet for [RETURN_AFTER_MS] (an action's own follow-up, such as a paste menu after a long press, needs the window
 * focus for that long). A key needs the opposite: on a display without its own focus only the top focused display has
 * a focused window, so before a key [forKey] gives the focus to the virtual display's top task, then hands it back
 * after the same quiet time. Every focus change is best effort: a failed call is counted and logged once, and the
 * action itself goes on.
 *
 * The return is checked for every display (a ROM that ignores STEAL_TOP_FOCUS_DISABLED is caught too); the borrow
 * for keys only happens on displays without their own focus, where it is needed.
 */
internal class FocusReturn(
    private val port: Port,
    private val post: (delayMs: Long, run: () -> Unit) -> Unit,
    private val clock: () -> Long = SystemClock::uptimeMillis,
    /** Called with true when the first display is tracked and false when the last one goes. */
    private val watching: (Boolean) -> Unit = {},
) {
    interface Port {
        /** The display that holds the system's top focus now; null when it cannot be read. */
        fun focusedDisplay(): Int?
        /** Focus the top focusable task on [displayId]; false when no call could be made. */
        fun focusTop(displayId: Int): Boolean
    }

    class Stats(
        val trusted: Boolean?,
        val ownFocus: Boolean?,
        val inputs: Int,
        val taken: Int,
        val returned: Int,
        val returnFailed: Int,
        val lent: Int,
        val lendFailed: Int,
    )

    private class Tracked(val trusted: Boolean, val ownFocus: Boolean)

    private val lock = Any()
    private val tracked = HashMap<Int, Tracked>()
    private var last: Tracked? = null
    private var dueAt = 0L
    private var posted = false
    /** Keys being injected now; a return waits until they are done. */
    private var keys = 0
    /** Serialises the focus changes themselves (a return and a borrow never interleave). */
    private val moving = Any()

    private var inputs = 0
    private var taken = 0
    private var returned = 0
    private var returnFailed = 0
    private var lent = 0
    private var lendFailed = 0

    fun track(displayId: Int, trusted: Boolean, ownFocus: Boolean) {
        val first = synchronized(lock) {
            val wasEmpty = tracked.isEmpty()
            Tracked(trusted, ownFocus).also { tracked[displayId] = it; last = it }
            wasEmpty
        }
        if (first) watching(true)
    }

    fun untrack(displayId: Int) {
        val none = synchronized(lock) { tracked.remove(displayId) != null && tracked.isEmpty() }
        if (none) watching(false)
    }

    fun untrackAll() {
        val had = synchronized(lock) { tracked.isNotEmpty().also { tracked.clear() } }
        if (had) watching(false)
    }

    /** Something was done on [displayId] (input, a start): hand the focus back once it has been quiet. */
    fun touched(displayId: Int) {
        synchronized(lock) {
            if (displayId !in tracked) return
            inputs++
            scheduleLocked()
        }
    }

    /** The task stack changed somewhere: check again once things are quiet, if a display of ours is alive. */
    fun hint() {
        synchronized(lock) {
            if (tracked.isEmpty()) return
            scheduleLocked()
        }
    }

    /** Runs a key injection on [displayId], giving that display the top focus first when it has none of its own. */
    fun <T> forKey(displayId: Int, inject: () -> T): T {
        val shared = synchronized(lock) {
            tracked[displayId]?.let { t ->
                inputs++
                keys++
                dueAt = clock() + RETURN_AFTER_MS
                !t.ownFocus
            }
        } ?: return inject()
        try {
            if (shared) synchronized(moving) {
                if (port.focusedDisplay() != displayId) {
                    val ok = port.focusTop(displayId) && port.focusedDisplay() == displayId
                    synchronized(lock) { if (ok) lent++ else lendFailed++ }
                }
            }
            return inject()
        } finally {
            synchronized(lock) {
                keys--
                if (displayId in tracked) scheduleLocked()
            }
        }
    }

    fun stats(): Stats = synchronized(lock) {
        Stats(last?.trusted, last?.ownFocus, inputs, taken, returned, returnFailed, lent, lendFailed)
    }

    private fun scheduleLocked() {
        dueAt = clock() + RETURN_AFTER_MS
        if (!posted) {
            posted = true
            post(RETURN_AFTER_MS, ::fire)
        }
    }

    private fun fire() {
        val wait = synchronized(lock) {
            val left = maxOf(dueAt - clock(), if (keys > 0) RETURN_AFTER_MS else 0L)
            if (left <= 0) posted = false
            left
        }
        if (wait > 0) post(wait, ::fire) else returnNow()
    }

    /** Hands the top focus back to the main screen if a display of ours holds it. */
    fun returnNow() {
        synchronized(moving) {
            val ours = synchronized(lock) { if (keys > 0) return; tracked.keys.toSet() }
            if (ours.isEmpty()) return
            val focused = port.focusedDisplay() ?: return
            if (focused !in ours) return
            val ok = port.focusTop(Display.DEFAULT_DISPLAY) && port.focusedDisplay().let { it != null && it !in ours }
            synchronized(lock) {
                taken++
                if (ok) returned++ else returnFailed++
            }
        }
    }

    companion object {
        /**
         * How long a display stays quiet before the focus goes back. A single action's follow-up runs within it (the
         * paste menu after a long press usually shows within a second), and the model's next step comes several seconds
         * later, so for most of a task the person's Back reaches their own screen.
         */
        const val RETURN_AFTER_MS = 2_000L
    }
}

/**
 * superline: the focus calls of [FocusReturn] on IActivityTaskManager, looked up once and kept.
 * `getFocusedRootTaskInfo` (12+) or `getFocusedStackInfo` (10–11) tells which display holds the top focus;
 * `focusTopTask(displayId)` (13+) focuses a display's top focusable task in one call, and `setFocusedTask(taskId)`
 * (10+) is used with the display's top visible, non-pinned task where it is missing. All need MANAGE_ACTIVITY_TASKS,
 * which shell holds.
 */
@SuppressLint("PrivateApi")
internal class FocusCalls(
    private val taskManager: () -> Any,
    private val tasksOn: (Int) -> List<Any>,
) : FocusReturn.Port {
    private val focusedInfo: Method? by lazy {
        listOf("getFocusedRootTaskInfo", "getFocusedStackInfo").firstNotNullOfOrNull { name ->
            runCatching { taskManager().javaClass.getMethod(name) }.getOrNull()
        }.also { if (it == null) Log.w(TAG, "focus return: no focused task query") }
    }
    private val focusTopTask: Method? by lazy {
        runCatching { taskManager().javaClass.getMethod("focusTopTask", Int::class.java) }.getOrNull()
    }
    private val setFocusedTask: Method? by lazy {
        runCatching { taskManager().javaClass.getMethod("setFocusedTask", Int::class.java) }.getOrNull()
    }
    @Volatile private var displayField: Pair<Class<*>, Field>? = null
    private val logged = HashSet<String>()

    override fun focusedDisplay(): Int? = try {
        focusedInfo?.invoke(taskManager())?.let { info ->
            val field = displayField?.takeIf { it.first == info.javaClass }?.second
                ?: info.javaClass.getField("displayId").also { displayField = info.javaClass to it }
            field.getInt(info)
        }
    } catch (t: Throwable) {
        once("focused", t)
        null
    }

    override fun focusTop(displayId: Int): Boolean {
        focusTopTask?.let { method ->
            try {
                method.invoke(taskManager(), displayId)
                return true
            } catch (t: Throwable) {
                once("focusTopTask", t)
            }
        }
        val method = setFocusedTask ?: return false
        return try {
            val task = tasksOn(displayId).firstOrNull(::focusable) ?: return false
            method.invoke(taskManager(), ShellService.TASK_INFO.getField("taskId").getInt(task))
            true
        } catch (t: Throwable) {
            once("setFocusedTask", t)
            false
        }
    }

    /** Visible (when the field exists) and not the picture-in-picture task, which never takes focus. */
    private fun focusable(task: Any): Boolean {
        val visible = runCatching { ShellService.TASK_INFO.getField("isVisible").getBoolean(task) }.getOrNull()
        return visible != false && windowingMode(task) != WINDOWING_MODE_PINNED
    }

    private fun windowingMode(task: Any): Int? = runCatching {
        val config = ShellService.TASK_INFO.getField("configuration").get(task)!!
        val window = config.javaClass.getField("windowConfiguration").get(config)!!
        window.javaClass.getMethod("getWindowingMode").invoke(window) as Int
    }.getOrNull()

    private fun once(what: String, t: Throwable) {
        if (synchronized(logged) { logged.add(what) }) Log.w(TAG, "focus return: $what failed", t)
    }

    private companion object {
        const val TAG = "MikaShell"
        const val WINDOWING_MODE_PINNED = 2 // WindowConfiguration.WINDOWING_MODE_PINNED
    }
}

/**
 * superline: tells [FocusReturn] when the task stack changes (a page started by the app itself also takes the focus),
 * through ITaskStackListener's onTaskFocusChanged (11+) and onTaskMovedToFront. Only a "check again" signal: the
 * arguments are not read. Registered while SuperLine has a display; without it the return still runs after input.
 */
@SuppressLint("PrivateApi")
internal class FocusSignal(private val taskManager: () -> Any, private val onChange: () -> Unit) {
    private val codes = listOf("onTaskFocusChanged", "onTaskMovedToFront").mapNotNull { callback ->
        runCatching {
            Class.forName("android.app.ITaskStackListener\$Stub")
                .getDeclaredField("TRANSACTION_$callback").apply { isAccessible = true }.getInt(null)
        }.getOrNull()
    }.toSet()
    private val signal = object : Binder() {
        init { attachInterface(null, TASK_LISTENER) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code in codes) {
                onChange()
                return true
            }
            if (code in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) return true
            return super.onTransact(code, data, reply, flags)
        }
    }
    private val listener: Any? by lazy {
        runCatching {
            Class.forName("android.app.ITaskStackListener\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, signal)
        }.getOrNull()
    }
    private var registered = false

    @Synchronized fun listen(on: Boolean) {
        if (on == registered || codes.isEmpty()) return
        val l = listener ?: return
        val name = if (on) "registerTaskStackListener" else "unregisterTaskStackListener"
        runCatching { taskManager().javaClass.methods.first { it.name == name }.invoke(taskManager(), l) }
            .onSuccess { registered = on }
            .onFailure { Log.w("MikaShell", "focus return: $name failed", it) }
    }

    private companion object {
        const val TASK_LISTENER = "android.app.ITaskStackListener"
    }
}

/** superline: the thread [FocusReturn] waits on; started on first use. */
internal class FocusReturnThread {
    private val handler by lazy { Handler(HandlerThread("mika-focus-return").apply { start() }.looper) }
    fun post(delayMs: Long, run: () -> Unit) { handler.postDelayed(run, delayMs) }
}
