package com.superline.app.backup

/**
 * The backup page's words in the patient build. The upstream texts talk about API keys, tokens and model providers,
 * which a patient neither has nor can act on; what the file holds and how to treat it stays said.
 */
internal object PatientBackupCopy {
    const val WARNING = "备份文件没有加密，里面有你的聊天、记忆和登录信息。请自己收好，不要发给别人，导入后就删掉。"
    const val INCLUDED = "聊天、记忆、技能、任务记录、设置和登录信息。"
    const val EXCLUDED = "不包含：手机操作的配对和无障碍开关（导入后要重新打开）、文件库里的附件、语音包（恢复后重新下载）。"
    const val REPLACE = "这台手机已经有聊天记录和设置，导入后会换成备份里的。"

    fun savedWithGaps(files: Int) = "备份已保存：$files 个文件。有几项登录信息读不出来，没有放进去。"
}
