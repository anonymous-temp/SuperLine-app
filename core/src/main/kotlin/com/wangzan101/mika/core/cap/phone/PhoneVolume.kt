package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.SystemAction
import com.wangzan101.mika.core.screen.uistate.VolumeOperation
import com.wangzan101.mika.core.screen.uistate.VolumeStream
import com.wangzan101.mika.core.tool.ArgError
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Entry
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.ok
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.put

// superline: The model chooses the stream and operation; the port applies the selected action.
internal object PhoneVolume : PhoneTool {
    override val verb = Verb.Volume
    override val label = "调音量"
    override val risk = Risk.Write
    override val entry = Entry.Alone
    override val offScreen = true
    override val logged = true

    private val streams = VolumeStream.entries.associateBy { it.name.lowercase() }
    private val operations = VolumeOperation.entries.associateBy { it.name.lowercase() }

    override val def = ToolDef("phone_volume", Prompts.tool("phone_volume"), mapOf(
        "stream" to str("Which volume to read or change.", streams.keys.toList()),
        "operation" to str("Read the levels, raise or lower by one step, or set a level.", operations.keys.toList()),
        "level" to int("Volume level, required only for set. Use the range returned by get.", min = 0),
    ), listOf("stream", "operation"))

    override fun available(ctx: ToolContext) = ctx.phone.screen.hasVolumeControl

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val stream = streams[a.str("stream")] ?: throw ArgError("stream", "use media, ring, alarm or call")
        val operation = operations[a.str("operation")] ?: throw ArgError("operation", "use get, raise, lower or set")
        val level = a.int("level", 0, Int.MAX_VALUE)
        if (operation == VolumeOperation.Set && level == null) throw ArgError("level", "set requires a level")
        if (operation != VolumeOperation.Set && level != null) throw ArgError("level", "only set accepts a level")

        val result = ctx.phone.screen.systemAction(SystemAction.Volume(stream, operation, level))
        val failure = result.result as? ActionResult.Failed
        if (failure != null) return fail(failure.reason, failure.hint ?: "这会儿用不了手机音量设置。")
        val volume = result.volume ?: return fail("volume_unavailable", "这会儿读不到手机音量。")
        val name = when (stream) {
            VolumeStream.Media -> "媒体"
            VolumeStream.Ring -> "铃声"
            VolumeStream.Alarm -> "闹钟"
            VolumeStream.Call -> "通话"
        }
        val status = when {
            operation == VolumeOperation.Get -> "现在是"
            volume.before == volume.level -> "还是"
            else -> "调到了"
        }
        val message = "${name}音量$status ${volume.level} 档，最高 ${volume.max} 档。"
        return ok {
            put("stream", stream.name.lowercase())
            put("level", volume.level)
            put("min", volume.min)
            put("max", volume.max)
            put("message", message)
        }.with(observations = listOf(Observation(ObsKind.Fact, message, source = PHONE)),
            committed = operation != VolumeOperation.Get && volume.before != volume.level)
    }
}
