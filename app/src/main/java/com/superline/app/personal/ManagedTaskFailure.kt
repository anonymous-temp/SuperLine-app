package com.superline.app.personal

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

// A task's failure reason is shown as Mika wrote it. The one addition is this pointer: a reason that says phone
// control is not set up gets one line naming where to set it up.
private val phoneSetupFailure = Regex(
    "phone_unavailable|设置手机操作|无障碍服务|手机(?:操作|助手).{0,8}(?:没准备好|不可用|未就绪|已停止|无法|失败)|" +
        "phone control.{0,10}(?:ready|unavailable|set up)|phone helper|accessibility service",
    RegexOption.IGNORE_CASE,
)

internal const val PHONE_SETUP_POINTER = "手机操作还没设好。去设置里点「设置手机操作」，弄好再试。"

/** The one-line pointer to phone setup when [reason] is the phone-control-not-set-up case; null for any other reason. */
internal fun phoneSetupPointer(reason: String): String? = PHONE_SETUP_POINTER.takeIf { phoneSetupFailure.containsMatchIn(reason) }

/** Draws the pointer under a failure bubble; nothing for any other reason. */
@Composable
internal fun PhoneSetupPointer(reason: String, modifier: Modifier = Modifier) {
    val pointer = phoneSetupPointer(reason) ?: return
    Text(pointer, modifier, style = MikaType.Caption, color = MikaTheme.colors.ink2)
}
