package com.superline.app.diag

import android.os.Bundle
import com.wangzan101.mika.cap.phone.shell.ShellService

/**
 * superline: one note per app version and installation about how SuperLine's virtual display behaves on this phone
 * (trusted or not, own focus or not, how often the top focus had to be handed back to the main screen), sent with the
 * feedback API as kind "diagnostic". It carries device facts only: no account, no conversation, no app names.
 *
 * The upstream build never sets [sink], so nothing is collected there; the managed installation sets it on start.
 */
object DisplayDiagnostics {
    /** Receives the focus counts when a display used for actions ends; null outside the managed build. */
    @Volatile var sink: ((Focus) -> Unit)? = null

    /** The server keeps diagnostic notes up to 2,000 characters. */
    const val LIMIT = 2_000

    class Focus(
        val trusted: Boolean?,
        val ownFocus: Boolean?,
        val inputs: Int,
        val taken: Int,
        val returned: Int,
        val returnFailed: Int,
        val lent: Int,
        val lendFailed: Int,
    )

    class Device(
        val sdk: Int,
        val release: String,
        val manufacturer: String,
        val brand: String,
        val model: String,
        val buildDisplay: String,
        val incremental: String,
    )

    /** Called as a display is released; [read] asks the helper for its counts (null from an older helper). */
    fun displayEnded(read: () -> Bundle?) {
        val target = sink ?: return
        val stats = runCatching(read).getOrNull() ?: return
        val focus = runCatching { focus(stats) }.getOrNull() ?: return
        // A display nothing was done on says little about focus; wait for one a task used.
        if (focus.inputs == 0) return
        target(focus)
    }

    fun focus(b: Bundle) = Focus(
        trusted = b.flag(ShellService.FOCUS_TRUSTED),
        ownFocus = b.flag(ShellService.FOCUS_OWN),
        inputs = b.getInt(ShellService.FOCUS_INPUTS),
        taken = b.getInt(ShellService.FOCUS_TAKEN),
        returned = b.getInt(ShellService.FOCUS_RETURNED),
        returnFailed = b.getInt(ShellService.FOCUS_RETURN_FAILED),
        lent = b.getInt(ShellService.FOCUS_LENT),
        lendFailed = b.getInt(ShellService.FOCUS_LEND_FAILED),
    )

    private fun Bundle.flag(key: String): Boolean? = if (containsKey(key)) getBoolean(key) else null

    fun device() = Device(
        sdk = android.os.Build.VERSION.SDK_INT,
        release = android.os.Build.VERSION.RELEASE.orEmpty(),
        manufacturer = android.os.Build.MANUFACTURER.orEmpty(),
        brand = android.os.Build.BRAND.orEmpty(),
        model = android.os.Build.MODEL.orEmpty(),
        buildDisplay = android.os.Build.DISPLAY.orEmpty(),
        incremental = android.os.Build.VERSION.INCREMENTAL.orEmpty(),
    )

    /** The note's text: one fact per line, each value cut to a short length, the whole within [LIMIT]. */
    fun text(device: Device, focus: Focus, appVersion: String): String {
        fun v(value: String) = value.replace('\n', ' ').trim().take(VALUE_MAX).ifEmpty { "unknown" }
        fun yesNo(value: Boolean?) = when (value) { true -> "yes"; false -> "no"; null -> "unknown" }
        return listOf(
            "virtual display focus",
            "app=${v(appVersion)}",
            "sdk=${device.sdk} android=${v(device.release)}",
            "manufacturer=${v(device.manufacturer)} brand=${v(device.brand)} model=${v(device.model)}",
            "build_display=${v(device.buildDisplay)}",
            "incremental=${v(device.incremental)}",
            "display_trusted=${yesNo(focus.trusted)} own_focus=${yesNo(focus.ownFocus)}",
            "actions=${focus.inputs} focus_taken=${focus.taken} returned=${focus.returned} return_failed=${focus.returnFailed}",
            "key_focus_given=${focus.lent} key_focus_failed=${focus.lendFailed}",
        ).joinToString("\n").take(LIMIT)
    }

    private const val VALUE_MAX = 120
}
