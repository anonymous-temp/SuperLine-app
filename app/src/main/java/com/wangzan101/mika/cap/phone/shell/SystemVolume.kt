package com.wangzan101.mika.cap.phone.shell

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.SystemAction
import com.wangzan101.mika.core.screen.uistate.SystemActionResult
import com.wangzan101.mika.core.screen.uistate.VolumeOperation
import com.wangzan101.mika.core.screen.uistate.VolumeReading
import com.wangzan101.mika.core.screen.uistate.VolumeStream

// superline: Read and change the device's volume without opening an app or connecting the shell.
internal object SystemVolume {
    fun apply(context: Context, action: SystemAction.Volume): SystemActionResult {
        val audio = context.getSystemService(AudioManager::class.java)
            ?: return failed("volume_unavailable", "这会儿用不了手机音量设置。")
        val stream = when (action.stream) {
            VolumeStream.Media -> AudioManager.STREAM_MUSIC
            VolumeStream.Ring -> AudioManager.STREAM_RING
            VolumeStream.Alarm -> AudioManager.STREAM_ALARM
            VolumeStream.Call -> AudioManager.STREAM_VOICE_CALL
        }
        fun ringBlockedByDnd(): Boolean {
            if (action.stream != VolumeStream.Ring || action.operation == VolumeOperation.Get) return false
            return when (runCatching { context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter }.getOrNull()) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY, NotificationManager.INTERRUPTION_FILTER_ALARMS,
                NotificationManager.INTERRUPTION_FILTER_NONE -> true
                else -> false
            }
        }

        return try {
            val min = audio.getStreamMinVolume(stream)
            val max = audio.getStreamMaxVolume(stream)
            val before = audio.getStreamVolume(stream)
            val target = when (action.operation) {
                VolumeOperation.Get -> before
                VolumeOperation.Raise -> if (before < max) before + 1 else before
                VolumeOperation.Lower -> if (before > min) before - 1 else before
                VolumeOperation.Set -> action.level?.takeIf { it in min..max }
                    ?: return failed("volume_out_of_range", "这项音量只能调到 $min 到 $max 档。")
            }
            if (action.operation != VolumeOperation.Get && audio.isVolumeFixed) {
                return failed("volume_fixed", "这部手机的音量是固定的。")
            }
            when (action.operation) {
                VolumeOperation.Get -> Unit
                VolumeOperation.Raise -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, 0)
                VolumeOperation.Lower -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, 0)
                VolumeOperation.Set -> audio.setStreamVolume(stream, target, 0)
            }
            val after = audio.getStreamVolume(stream)
            if (after == before && target != before && ringBlockedByDnd()) return dndFailure()
            SystemActionResult(ActionResult.Ok(), volume = VolumeReading(before, after, min, max))
        } catch (_: SecurityException) {
            if (ringBlockedByDnd()) dndFailure()
            else failed("volume_restricted", "手机现在不允许调这项音量。")
        }
    }

    private fun dndFailure() = failed("volume_dnd", "手机开着勿扰模式，这会儿调不了铃声。")

    private fun failed(reason: String, message: String) = SystemActionResult(ActionResult.Failed(reason, message))
}
