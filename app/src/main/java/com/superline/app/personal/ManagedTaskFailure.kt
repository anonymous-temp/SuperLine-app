package com.superline.app.personal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.personal.isPhoneInstruction
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

internal data class ManagedTaskFailure(val summary: String, val detail: String)

private val phoneSetupFailure = Regex(
    "phone_unavailable|设置手机操作|无障碍服务|手机(?:操作|助手).{0,8}(?:没准备好|不可用|未就绪|已停止|无法|失败)|" +
        "phone control.{0,10}(?:ready|unavailable|set up)|phone helper|accessibility service",
    RegexOption.IGNORE_CASE,
)

internal fun managedTaskFailure(reason: String, goal: String): ManagedTaskFailure {
    if (phoneSetupFailure.containsMatchIn(reason)) return ManagedTaskFailure(
        "没办成：手机操作暂时不可用，可以在设置里完成手机操作引导后再试",
        "打开设置里的「设置手机操作」，按引导检查手机助手和无障碍服务是否已连接。",
    )
    val detail = safeTaskDetails(safeConfirmationText(reason).lines(), goal).joinToString("\n")
    return ManagedTaskFailure("没办成：这项任务暂时无法完成，可以稍后再试",
        detail.ifBlank { "任务没有返回可显示的原因。" })
}

internal fun safeTaskDetails(lines: List<String>, goal: String): List<String> {
    val instructions = goal.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    return lines.map(String::trim).filter { line ->
        line.isNotEmpty() && !com.superline.app.progress.PatientProgressText.internalText(line) && !isPhoneInstruction(line) && instructions.none { line.contains(it) }
    }
}

@Composable
internal fun ManagedTaskFailureContent(failure: ManagedTaskFailure, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colors = MikaTheme.colors
    Column(modifier.fillMaxWidth()) {
        Text(failure.summary, style = MikaType.Body, color = colors.ink)
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起详情" else "查看详情") }
        if (expanded) Text(failure.detail, style = MikaType.Body, color = colors.ink2)
    }
}
