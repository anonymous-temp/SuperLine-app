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

internal data class ManagedTaskFailure(val summary: String, val detail: String) {
    val hasMoreDetail: Boolean get() = detail.replace("。", "").let { it.isNotBlank() && it !in summary.replace("。", "") }
}

private val phoneSetupFailure = Regex(
    "phone_unavailable|设置手机操作|无障碍服务|手机(?:操作|助手).{0,8}(?:没准备好|不可用|未就绪|已停止|无法|失败)|" +
        "phone control.{0,10}(?:ready|unavailable|set up)|phone helper|accessibility service",
    RegexOption.IGNORE_CASE,
)

// FX6C: The bubble says why in one sentence and what he can do next; "查看详情" keeps the whole reason.
// Reasons written by the phone task's own stop rules are said in plain words.
private const val TRY_LATER = "你可以自己在手机上弄一下，或者等会儿让我再试。"
private val knownReasons: List<Pair<Regex, String>> = listOf(
    Regex("连续 ?\\d+ ?次没有读到新数据|已安全停止\\(read_loop\\)") to
        "同一页看了好几遍，没找到要点的地方。你可以自己打开看看，或者换个说法让我再试。",
    Regex("已安全停止\\((?:no_progress|repeating_action)\\)") to "点了几次，页面一直没变化，先停下了。$TRY_LATER",
    Regex("已安全停止\\(too_many_failures\\)") to "在手机上的操作连着出错，先停下了。$TRY_LATER",
    Regex("已安全停止\\(") to "为了安全先停下了。$TRY_LATER",
    Regex("已达到 ?\\d+ ?步上限") to "试了很多步还没办完，先停下了。说得再具体一点，我再试。",
    Regex("任务中断了|运行中断了|中途断了|interrupted") to "手机助手中途断了。再跟我说一次就重新办。",
    Regex("模型停止了操作|没有给出(?:回答|结果)|没被服务端识别") to "这次没得出结果。等会儿再试一次。",
    Regex("连接模型服务失败|模型服务(?:出错|限流)|模型的回复还没传完|网络代理|请检查网络") to "小茵这会儿连不上。等一会儿再试。",
    Regex("Token 的预算上限|额度已用完") to "今天能用的额度用完了，明天再试。",
)
// Words of the phone runtime that mean nothing to him; sentences carrying them stay out of what he reads.
private val internalWords = Regex("工具|接口|模型|Token|token|数据源|服务器|服务端|平台|配置|凭证|回执|写入|任务队列|沙箱|sandbox|API|无障碍树|控件树")
private val plainWords = listOf("读取界面元素" to "看屏幕", "界面元素" to "屏幕上的内容", "控件" to "按钮")
private val nextStep = Regex("你可以|可以自己|你自己|请你|再试|换个|去设置|打开设置")

/** Each line in plain words, without the sentences that carry runtime words. */
private fun plainLines(lines: List<String>): List<List<String>> = lines.map { line ->
    line.split(Regex("(?<=[。！？!?；;])"))
        .map { sentence -> plainWords.fold(sentence.trim()) { text, (from, to) -> text.replace(from, to) } }
        // Merge of FX6B + FX6C: plain words first, then drop sentences that still carry runtime or machine words.
        .filter { it.isNotEmpty() && !internalWords.containsMatchIn(it) && !com.superline.app.progress.PatientProgressText.internalText(it) }
}.filter { it.isNotEmpty() }

internal fun managedTaskFailure(reason: String, goal: String): ManagedTaskFailure {
    if (phoneSetupFailure.containsMatchIn(reason)) return ManagedTaskFailure(
        "没办成：手机操作还没设好。去设置里点「设置手机操作」，弄好再试。",
        "在设置里打开「设置手机操作」，照着步骤做一遍。",
    )
    val lines = plainLines(safeTaskDetails(safeConfirmationText(reason).lines(), goal, dropMachineText = false))
    fun detail(keep: (String) -> Boolean = { true }) =
        lines.map { it.filter(keep).joinToString("") }.filter(String::isNotEmpty).joinToString("\n")
    knownReasons.firstOrNull { (pattern, _) -> pattern.containsMatchIn(reason) }?.let { (pattern, plain) ->
        // The stop rule's own wording is replaced; anything else it carried (what was done before it stopped) stays.
        return ManagedTaskFailure("没办成：$plain", detail { !pattern.containsMatchIn(it) }.ifBlank { plain })
    }
    val sentences = lines.flatten()
    val why = sentences.firstOrNull()?.trimEnd('。', '；', ';')?.take(80)
        ?: return ManagedTaskFailure("没办成，这次没说清原因。$TRY_LATER", "没说明原因。")
    val then = sentences.getOrNull(1)?.takeIf { nextStep.containsMatchIn(it) && it.length <= 80 }
        ?: TRY_LATER.takeUnless { nextStep.containsMatchIn(why) }.orEmpty()
    return ManagedTaskFailure("没办成：$why。$then".trimEnd(), detail())
}

internal fun safeTaskDetails(lines: List<String>, goal: String, dropMachineText: Boolean = true): List<String> {
    val instructions = goal.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    return lines.map(String::trim).filter { line ->
        // The failure bubble filters machine words per sentence in plainLines, after "控件"/"界面元素" become plain words.
        line.isNotEmpty() && !(dropMachineText && com.superline.app.progress.PatientProgressText.internalText(line)) &&
            !isPhoneInstruction(line) && instructions.none { line.contains(it) }
    }
}

@Composable
internal fun ManagedTaskFailureContent(failure: ManagedTaskFailure, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colors = MikaTheme.colors
    Column(modifier.fillMaxWidth()) {
        Text(failure.summary, style = MikaType.Body, color = colors.ink)
        // FX6C: Only offer details that say more than the bubble already does.
        if (failure.hasMoreDetail) {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起详情" else "查看详情") }
            if (expanded) Text(failure.detail, style = MikaType.Body, color = colors.ink2)
        }
    }
}
