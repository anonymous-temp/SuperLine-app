package com.superline.app.progress

import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.agent.RunProgress
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.personal.PersonalTask

object PatientProgressText {
    const val WORKING = "正在办"
    private const val PREPARING = "正在准备"
    private const val THINKING = "在想"
    private const val QUEUED = "排队中"
    private const val SAVING = "正在保存结果"

    private val identifier = Regex("""[A-Za-z][A-Za-z0-9]*(?:[._][A-Za-z0-9_]+)+|[a-z]+[A-Z][A-Za-z0-9]*|[A-Za-z][A-Za-z0-9_]*\s*\(""")
    // Words that describe how the phone is driven; the patient reads "正在办" instead.
    private val machineWords = Regex("界面元素|无障碍|控件|节点|工具|接口|参数|没有写入|截图|读取界面")
    fun internalText(text: String) = identifier.containsMatchIn(text) || machineWords.containsMatchIn(text)
    fun label(text: String?) = text?.takeIf { it.any { ch -> ch.code in 0x3400..0x9fff } && !internalText(it) } ?: WORKING
    fun failure(text: String) = if (internalText(text)) "这一步未能完成。" else text
    fun activity(event: RunEvent.Activity) = event.copy(
        target = event.target?.takeUnless(::internalText),
        title = event.title?.takeUnless(::internalText),
    )

    fun running(state: TaskState.Running, title: (String) -> String? = PatientToolTitles.managed::label): String =
        when (val progress = state.progress) {
            is RunProgress.Replay -> "正在办，第 ${progress.step} 步"
            is RunProgress.Batch -> WORKING
            is RunProgress.WaitingForApp -> "等另一件事用完手机"
            is RunProgress.Task -> WORKING
            null -> when {
                state.tool != null -> label(state.tool?.let(title))
                state.step == 0 -> PREPARING
                else -> THINKING
            }
        }

    fun storedDetail(task: PersonalTask, shown: String): String = when (task.status) {
        "running" -> if (task.detailSystemType == "patient_progress") label(shown) else WORKING
        "queued" -> QUEUED
        "finishing" -> SAVING
        "failed" -> failure(shown)
        else -> shown
    }
}
