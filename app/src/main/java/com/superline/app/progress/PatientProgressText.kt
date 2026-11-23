package com.superline.app.progress

import com.wangzan101.mika.core.agent.RunProgress
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.personal.PersonalTask

object PatientProgressText {
    const val WORKING = "正在办理"
    private const val PREPARING = "正在准备"
    private const val THINKING = "在想"
    private const val QUEUED = "正在排队"
    private const val SAVING = "正在保存结果"

    fun running(state: TaskState.Running, title: (String) -> String? = PatientToolTitles.managed::label): String =
        when (val progress = state.progress) {
            is RunProgress.Replay -> "正在办理第 ${progress.step} 步"
            is RunProgress.Batch -> WORKING
            is RunProgress.WaitingForApp -> "等另一件事用完手机"
            is RunProgress.Task -> WORKING
            null -> when {
                state.tool != null -> state.tool?.let(title) ?: WORKING
                state.step == 0 -> PREPARING
                else -> THINKING
            }
        }

    fun storedDetail(task: PersonalTask, shown: String): String = when (task.status) {
        "running" -> if (task.detailSystemType == "patient_progress") shown else WORKING
        "queued" -> QUEUED
        "finishing" -> SAVING
        else -> shown
    }
}
